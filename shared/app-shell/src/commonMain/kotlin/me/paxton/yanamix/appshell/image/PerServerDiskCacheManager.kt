package me.paxton.yanamix.appshell.image

import coil3.disk.DiskCache

class ImageCacheManager(
    val diskCache: DiskCache,
) {
    fun clearUrls(urls: List<String>) {
        urls.forEach { url -> diskCache.remove(url) }
    }
}
