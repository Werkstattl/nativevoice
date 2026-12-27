// AGPL-3.0-only with the Google Play permission in app/src/main/assets/licenses/NativeVoice.txt.
package com.werkstattl.nativevoice.billing

import android.app.Activity
import android.app.Application
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import com.werkstattl.nativevoice.R
import java.util.Locale
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

enum class PremiumPlan {
    LIFETIME,
    SUBSCRIPTION
}

data class PremiumOffers(
    val lifetimePrice: String? = null,
    val subscriptionPrice: String? = null,
    val subscriptionPeriod: String? = null,
    val subscriptionTrial: String? = null,
    val isLoading: Boolean = true,
    val purchaseCheckFailed: Boolean = false
) {
    val isLifetimeAvailable: Boolean get() = lifetimePrice != null
    val isSubscriptionAvailable: Boolean get() = subscriptionPrice != null
}

class PremiumBillingManager(
    application: Application,
    private val lifetimeProductId: String,
    private val subscriptionProductId: String,
    private val subscriptionBasePlanId: String,
    private val onPremiumChanged: (Boolean) -> Unit,
    private val onOffersChanged: (PremiumOffers) -> Unit,
    private val onStatus: (Int) -> Unit
) {
    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> handlePurchaseUpdate(purchases)
            BillingClient.BillingResponseCode.USER_CANCELED -> onStatus(R.string.purchase_canceled)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                onStatus(R.string.premium_owned)
                queryAllPurchases()
            }
            else -> onStatus(R.string.purchase_failed)
        }
    }

    private val billingClient = BillingClient.newBuilder(application)
        .setListener(purchasesUpdatedListener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .build()

    private var lifetimeProductDetails: ProductDetails? = null
    private var subscriptionProductDetails: ProductDetails? = null
    private var subscriptionOfferToken: String? = null

    private var lifetimeOwned = false
    private var subscriptionActive = false
    private var offers = PremiumOffers()
    private var pendingProductQueries = 0

    init {
        startConnection()
    }

    private fun startConnection() {
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                    showPlayUnavailable()
                    return
                }

                pendingProductQueries = 2
                queryAllPurchases()
                queryLifetimeDetails()
                querySubscriptionDetails()
            }

            override fun onBillingServiceDisconnected() {
                showPlayUnavailable()
            }
        })
    }

    // Background Play availability belongs in the export dialog, not the speech status.
    private fun showPlayUnavailable() {
        pendingProductQueries = 0
        offers = PremiumOffers(isLoading = false)
        onOffersChanged(offers)
    }

    private fun publishProductResult(updated: PremiumOffers) {
        if (pendingProductQueries == 0) return
        pendingProductQueries--
        offers = updated.copy(isLoading = pendingProductQueries > 0)
        onOffersChanged(offers)
    }

    private fun queryLifetimeDetails() {
        queryProductDetails(lifetimeProductId, BillingClient.ProductType.INAPP) { details ->
            lifetimeProductDetails = details
            publishProductResult(offers.copy(lifetimePrice = details?.oneTimePurchaseOfferDetails?.formattedPrice))
        }
    }

    private fun querySubscriptionDetails() {
        queryProductDetails(subscriptionProductId, BillingClient.ProductType.SUBS) { details ->
            subscriptionProductDetails = details
            // Cheapest total wins so intro/trial offers are preferred over the bare base plan.
            val offer = details?.subscriptionOfferDetails
                ?.filter { it.basePlanId == subscriptionBasePlanId }
                ?.minByOrNull { candidate ->
                    candidate.pricingPhases.pricingPhaseList.sumOf { it.priceAmountMicros }
                }
            subscriptionOfferToken = offer?.offerToken

            val phases = offer?.pricingPhases?.pricingPhaseList.orEmpty()
            val recurringPhase = phases.lastOrNull { it.priceAmountMicros > 0L } ?: phases.lastOrNull()
            val trialPhase = phases.firstOrNull { it.priceAmountMicros == 0L }

            publishProductResult(offers.copy(
                subscriptionPrice = recurringPhase?.formattedPrice,
                subscriptionPeriod = recurringPhase?.billingPeriod,
                subscriptionTrial = trialPhase?.billingPeriod
            ))
        }
    }

    private fun queryProductDetails(
        productId: String,
        productType: String,
        onResult: (ProductDetails?) -> Unit
    ) {
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(productId)
                        .setProductType(productType)
                        .build()
                )
            )
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, productDetailsResult ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                onResult(null)
                return@queryProductDetailsAsync
            }

            onResult(productDetailsResult.productDetailsList.firstOrNull { it.productId == productId })
        }
    }

    private fun queryAllPurchases() {
        queryPurchases(BillingClient.ProductType.INAPP)
        queryPurchases(BillingClient.ProductType.SUBS)
    }

    private fun queryPurchases(productType: String) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(productType)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                offers = offers.copy(purchaseCheckFailed = true)
                onOffersChanged(offers)
                return@queryPurchasesAsync
            }

            val isSubscription = productType == BillingClient.ProductType.SUBS
            val productId = if (isSubscription) subscriptionProductId else lifetimeProductId
            val entitled = purchases.any { purchase ->
                purchase.products.contains(productId) &&
                    purchase.purchaseState == Purchase.PurchaseState.PURCHASED
            }

            if (isSubscription) {
                subscriptionActive = entitled
            } else {
                lifetimeOwned = entitled
            }

            purchases
                .filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged }
                .forEach { acknowledgePurchase(it) }

            onPremiumChanged(lifetimeOwned || subscriptionActive)
        }
    }

    private fun handlePurchaseUpdate(purchases: List<Purchase>?) {
        purchases.orEmpty().forEach { purchase ->
            if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
                onStatus(R.string.purchase_pending)
                return@forEach
            }

            if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return@forEach

            if (purchase.products.contains(lifetimeProductId)) lifetimeOwned = true
            if (purchase.products.contains(subscriptionProductId)) subscriptionActive = true

            if (!purchase.isAcknowledged) {
                acknowledgePurchase(purchase)
            }
        }

        onPremiumChanged(lifetimeOwned || subscriptionActive)
    }

    private fun acknowledgePurchase(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()

        billingClient.acknowledgePurchase(params) { billingResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                onStatus(R.string.premium_unlocked)
            } else {
                onStatus(R.string.purchase_unconfirmed)
            }
        }
    }

    fun launchPurchase(activity: Activity, plan: PremiumPlan): Boolean {
        val details = when (plan) {
            PremiumPlan.LIFETIME -> lifetimeProductDetails
            PremiumPlan.SUBSCRIPTION -> subscriptionProductDetails
        } ?: return false

        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)

        if (plan == PremiumPlan.SUBSCRIPTION) {
            val offerToken = subscriptionOfferToken ?: return false
            productParams.setOfferToken(offerToken)
        }

        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams.build()))
            .build()
        val result = billingClient.launchBillingFlow(activity, params)
        return result.responseCode == BillingClient.BillingResponseCode.OK
    }

    fun endConnection() {
        billingClient.endConnection()
    }
}

/** Render Google Play's ISO billing periods in the current app locale, including plurals. */
internal fun formatPeriod(isoPeriod: String?, locale: Locale): String? {
    val match = Regex("^P(\\d+)([DWMY])$").matchEntire(isoPeriod ?: return null) ?: return null
    val count = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val unit = when (match.groupValues[2]) {
        "D" -> MeasureUnit.DAY
        "W" -> MeasureUnit.WEEK
        "M" -> MeasureUnit.MONTH
        "Y" -> MeasureUnit.YEAR
        else -> return null
    }
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).format(Measure(count, unit))
}
