package com.alic.ai.security

/**
 * Returns the developer details for the app. This does not verify the signing certificate or
 * contact any server: it only exposes [DeveloperInfo], so the app never claims a check it does not run.
 */
object AppIdentityVerifier {
    fun developerName(): String = DeveloperInfo.NAME

    fun instagram(): String = "@" + DeveloperInfo.INSTAGRAM_HANDLE

    fun instagramUrl(): String = DeveloperInfo.INSTAGRAM_URL
}
