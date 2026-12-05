package com.nuvio.tv.core.image

import androidx.compose.runtime.Composable

/**
 * Returns a key that would increment when [imageUrl] gets a fresh version via background
 * revalidation. Always 0 here: the only emitter of [ImageInvalidationBus] is
 * StaleWhileRevalidateCacheStrategy, which is not installed (NuvioApplication uses
 * CacheControlCacheStrategy), so the old per-card collector never fired and was pure overhead.
 * If StaleWhileRevalidateCacheStrategy is ever restored, bring back the LaunchedEffect that
 * collects ImageInvalidationBus.events and the "_v$key" memory-cache-key suffix (plus the
 * placeholderMemoryCacheKey of the previous version) in ModernCarouselCard, ContentCard and
 * GridContentCard.
 */
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
@Composable
fun rememberImageRevalidationKey(imageUrl: String?): Int = 0
