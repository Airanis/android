package org.airanis.core.anonymize

import android.content.Context
import org.airanis.core.LocalModel
import org.airanis.core.Message

/**
 * The anonymizer's model on the phone: the phone's own language model (LocalModel, "phone-llm"), nearly
 * deterministic. Nothing leaves the phone. Throws when the model is not downloaded: the anonymizer then blocks.
 */
class PhoneDetector(private val context: Context) : Detector {
    override suspend fun ask(prompt: String): String {
        check(LocalModel.ready(context)) { "no model on this phone" }
        val answer = StringBuilder()
        LocalModel.answer(context, "", listOf(Message("user", prompt)), onLoading = {}, temperature = 0.1f) {
            answer.append(it)
        }
        return answer.toString()
    }
}
