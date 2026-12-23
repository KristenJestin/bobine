package org.bobine.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.bobine.core.DownloadRow
import org.bobine.core.Downloads

fun watchedDownloads(rows: List<DownloadRow>): List<DownloadRow> = emptyList()

fun removeQuestion(watched: List<DownloadRow>): String = ""

suspend fun removeWatched(downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO): Int = 0
