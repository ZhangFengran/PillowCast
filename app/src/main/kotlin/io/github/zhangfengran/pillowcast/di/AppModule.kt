/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.zhangfengran.pillowcast.core.datastore.SecureCookieStorage
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.parser.CompositeDouyinParser
import io.github.zhangfengran.pillowcast.parser.CustomApiDouyinParser
import io.github.zhangfengran.pillowcast.parser.DouyinAuthValidator
import io.github.zhangfengran.pillowcast.parser.DouyinParser
import io.github.zhangfengran.pillowcast.parser.SharePageDouyinParser
import io.github.zhangfengran.pillowcast.parser.WebViewDouyinParser
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Provides
    @Singleton
    fun provideDouyinAuthValidator(okHttpClient: OkHttpClient): DouyinAuthValidator =
        DouyinAuthValidator(okHttpClient)

    @Provides
    @Singleton
    fun provideDouyinParser(
        okHttpClient: OkHttpClient,
        settingsRepository: SettingsRepository,
        secureCookieStorage: SecureCookieStorage,
        webViewDouyinParser: WebViewDouyinParser,
    ): DouyinParser {
        val shareParser = SharePageDouyinParser(
            httpClient = okHttpClient,
            authCookieProvider = { secureCookieStorage.getCookieHeader() },
        )
        val endpointProvider: suspend () -> String = {
            settingsRepository.settings.first().customParserEndpoint
        }
        val customParser = CustomApiDouyinParser(okHttpClient, endpointProvider)
        return CompositeDouyinParser(
            sharePageParser = shareParser,
            customApiParser = customParser,
            customEndpointProvider = endpointProvider,
            webViewFallbackParser = webViewDouyinParser,
        )
    }
}
