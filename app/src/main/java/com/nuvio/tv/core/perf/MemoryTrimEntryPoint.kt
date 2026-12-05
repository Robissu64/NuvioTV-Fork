package com.nuvio.tv.core.perf

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MemoryTrimEntryPoint {
    fun memoryTrimmer(): MemoryTrimmer
}
