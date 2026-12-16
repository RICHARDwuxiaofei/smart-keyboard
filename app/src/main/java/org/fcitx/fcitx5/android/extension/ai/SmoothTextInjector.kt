/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import timber.log.Timber
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

class SmoothTextInjector(
    private val service: FcitxInputMethodService,
    private val scope: CoroutineScope
) {
    @Volatile
    private var activeJob: Job? = null

    fun isInjecting(): Boolean = activeJob?.isActive == true

    fun injectTextSmoothly(
        connection: InputConnection,
        text: String,
        onComplete: ((Boolean) -> Unit)? = null
    ): Job {
        activeJob?.cancel()
        val job = scope.launch(Dispatchers.Main.immediate) {
            val units = splitCodePoints(text)
            if (units.isEmpty()) {
                onComplete?.invoke(false)
                return@launch
            }
            var succeeded = false
            try {
                service.finishComposing()
                connection.finishComposingText()
                units.forEachIndexed { index, unit ->
                    coroutineContext.ensureActive()
                    val committed = connection.commitText(unit, 1)
                    if (!committed) {
                        throw CancellationException("InputConnection refused commitText at index=$index")
                    }
                    if (index < units.lastIndex) {
                        delay(Random.nextLong(MinDelayMs, MaxDelayMsExclusive))
                    }
                }
                succeeded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Smooth text injection stopped")
            } finally {
                onComplete?.invoke(succeeded)
            }
        }
        activeJob = job
        return job
    }

    fun inject(text: String, onComplete: ((Boolean) -> Unit)? = null): Job? {
        val connection = service.currentInputConnection ?: return null
        return injectTextSmoothly(connection, text, onComplete)
    }

    suspend fun injectTextSmoothlyBlocking(connection: InputConnection, text: String) {
        withContext(Dispatchers.Main.immediate) {
            injectTextSmoothly(connection, text).join()
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
    }

    companion object {
        const val MinDelayMs = 80L
        const val MaxDelayMsExclusive = 131L

        internal fun splitCodePoints(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val units = ArrayList<String>(text.length)
            var offset = 0
            while (offset < text.length) {
                val cp = text.codePointAt(offset)
                val count = Character.charCount(cp)
                units.add(text.substring(offset, offset + count))
                offset += count
            }
            return units
        }
    }
}
