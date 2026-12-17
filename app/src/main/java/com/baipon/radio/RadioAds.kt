package com.baipon.radio

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.VideoOptions
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val RADIO_NATIVE_AD_UNIT = "ca-app-pub-3664886958722859/1350336180"

internal class RadioAds(private val activity: ComponentActivity) {
    private val consent = UserMessagingPlatform.getConsentInformation(activity)
    private var disposed = false
    private var requested = false
    private var allowed = false
    private var requestGeneration = 0
    private var expiry: Job? = null

    var privacyOptionsRequired by mutableStateOf(false)
        private set
    var nativeAd by mutableStateOf<NativeAd?>(null)
        private set

    fun updateConsent() {
        consent.requestConsentInfoUpdate(activity, ConsentRequestParameters.Builder().build(), {
            if (!canUseActivity()) return@requestConsentInfoUpdate
            privacyOptionsRequired = isPrivacyOptionsRequired()
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { error ->
                error?.let { Log.w("RadioAds", "Ad privacy form: ${it.message}") }
                applyConsent()
            }
        }, { error ->
            Log.w("RadioAds", "Could not update ad consent: ${error.message}")
            applyConsent()
        })
    }

    fun showPrivacyOptions() {
        if (!canUseActivity() || !privacyOptionsRequired) return
        updateEligibility(false)
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { error ->
            error?.let { Log.w("RadioAds", "Ad privacy options: ${it.message}") }
            applyConsent()
        }
    }

    private fun applyConsent() {
        if (!canUseActivity()) return
        privacyOptionsRequired = isPrivacyOptionsRequired()
        updateEligibility(consent.canRequestAds())
    }

    private fun updateEligibility(eligible: Boolean) {
        allowed = eligible
        if (eligible) {
            loadForList()
        } else {
            requestGeneration++
            requested = false
            clearAd()
        }
    }

    private fun isPrivacyOptionsRequired() =
        consent.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    private fun loadForList() {
        if (requested || !allowed || !canUseActivity()) return
        requested = true
        val generation = requestGeneration
        val app = activity.applicationContext
        activity.lifecycleScope.launch(Dispatchers.IO) {
            MobileAds.initialize(app) {
                activity.runOnUiThread {
                    if (canUseActivity() && allowed && generation == requestGeneration) {
                        requestNativeAd(generation)
                    }
                }
            }
        }
    }

    private fun requestNativeAd(generation: Int) {
        AdLoader.Builder(activity, RADIO_NATIVE_AD_UNIT)
            .forNativeAd { ad ->
                if (!canUseActivity() || !allowed || generation != requestGeneration) {
                    ad.destroy()
                    return@forNativeAd
                }
                clearAd()
                nativeAd = ad
                expiry = activity.lifecycleScope.launch {
                    delay(60 * 60 * 1000L)
                    clearAd()
                }
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    Log.d("RadioAds", "Native ad unavailable (${error.code})")
                }
            })
            .withNativeAdOptions(NativeAdOptions.Builder()
                .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                .setVideoOptions(VideoOptions.Builder().setStartMuted(true).build())
                .build())
            .build()
            .loadAd(AdRequest.Builder().build())
    }

    private fun clearAd() {
        expiry?.cancel()
        expiry = null
        nativeAd?.destroy()
        nativeAd = null
    }

    fun dispose() {
        disposed = true
        clearAd()
    }

    private fun canUseActivity() = !disposed && !activity.isFinishing && !activity.isDestroyed
}
