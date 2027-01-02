package com.yassernull.robiangameturbo.services

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * In Shizuku's process: what the phone plays, captured with an audio policy as shell may make one
 * (MODIFY_AUDIO_ROUTING, CAPTURE_AUDIO_OUTPUT), with no screen sharing. The sound is looped back to
 * the capture and still rendered, so the phone keeps playing it (AudioMix.ROUTE_FLAG_LOOP_BACK_RENDER);
 * scrcpy captures a phone's playback the same way since Android 13. Apps that forbid capturing
 * their sound are left out by Android, as with the app's own capture.
 */
internal class ShellSound(private val context: Context?, leftOut: Set<Int>, private val rate: Int, private val channels: Int) {
    private val leftOut = java.util.Collections.synchronizedSet(HashSet(leftOut))
    @Volatile private var leftOutChanged = false
    @Volatile private var running = true
    private var worker: Thread? = null
    private var out: OutputStream? = null

    /** The pipe's end the app reads, or null where nothing can be captured. */
    fun start(): ParcelFileDescriptor? {
        val first = runCatching { Capture.open(context, leftOut.toSet(), rate, channels) }
            .onFailure { Log.w(TAG, "The phone's sound cannot be captured through Shizuku", it) }.getOrNull() ?: return null
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.onFailure { first.close() }.getOrNull() ?: return null
        val sink = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        out = sink
        worker = thread(name = "ShellSound") { pump(first, sink) }
        Log.i(TAG, "The phone's sound is captured through Shizuku, ${leftOut.size} apps left out")
        return pipe[0]
    }

    fun leaveOut(uid: Int) {
        if (leftOut.add(uid)) leftOutChanged = true
    }

    fun stop() {
        running = false
        // Closing the pipe ends the app's read and this side's write at once.
        runCatching { out?.close() }
        worker?.join(2_000)
    }

    private fun pump(first: Capture, sink: OutputStream) {
        var capture = first
        val chunk = ByteArray(CHUNK_FRAMES * channels * 2)
        try {
            capture.record.startRecording()
            while (running) {
                if (leftOutChanged) {
                    // Another app left out: a new policy, in the same pipe.
                    leftOutChanged = false
                    val next = runCatching { Capture.open(context, leftOut.toSet(), rate, channels) }.getOrNull()
                    if (next != null) {
                        capture.close()
                        next.record.startRecording()
                        capture = next
                    }
                }
                val read = capture.record.read(chunk, 0, chunk.size)
                if (read > 0) sink.write(chunk, 0, read)
            }
        } catch (_: IOException) {
            // The app closed its end: the recording ended.
        } catch (error: Exception) {
            Log.w(TAG, "The phone's sound stopped", error)
        } finally {
            capture.close()
            runCatching { sink.close() }
        }
    }

    /** One audio policy and the capture it gives. */
    private class Capture(val record: AudioRecord, private val policy: Any, private val context: Context?) {
        fun close() {
            runCatching { record.stop() }
            record.release()
            unregister(policy, context)
        }

        companion object {
            @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
            fun open(context: Context?, leftOut: Set<Int>, rate: Int, channels: Int): Capture {
                val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
                val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

                val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
                runCatching { ruleBuilderClass.getMethod("setTargetMixRole", Int::class.javaPrimitiveType).invoke(ruleBuilder, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null)) }
                val byUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
                val addRule = ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
                // What the app's own capture took: the game's sound, media, and sound with no usage.
                for (usage in listOf(AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN)) {
                    addRule.invoke(ruleBuilder, byUsage, AudioAttributes.Builder().setUsage(usage).build())
                }
                if (leftOut.isNotEmpty()) {
                    val byUid = ruleClass.getField("RULE_MATCH_UID").getInt(null)
                    val exclude = ruleBuilderClass.getMethod("excludeMixRule", Int::class.javaPrimitiveType, Any::class.java)
                    for (uid in leftOut) exclude.invoke(ruleBuilder, byUid, uid)
                }
                // Also apps that let only the system capture them; shell holds CAPTURE_AUDIO_OUTPUT.
                runCatching { ruleBuilderClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType).invoke(ruleBuilder, true) }
                val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
                mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                val loopBackRender = runCatching { mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null) }.getOrDefault(ROUTE_FLAG_LOOP_BACK_RENDER)
                mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, loopBackRender)
                val mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

                val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(context)
                policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
                val policy = policyBuilderClass.getMethod("build").invoke(policyBuilder) ?: error("no audio policy")
                val result = register(policy, policyClass, context)
                check(result == 0) { "registerAudioPolicy answered $result" }
                val record = try {
                    policyClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix) as? AudioRecord ?: error("no capture")
                } catch (error: Exception) {
                    unregister(policy, context)
                    throw error
                }
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    unregister(policy, context)
                    error("the capture did not start")
                }
                return Capture(record, policy, context)
            }

            // AudioManager.registerAudioPolicyStatic, or an AudioManager's own registerAudioPolicy.
            private fun register(policy: Any, policyClass: Class<*>, context: Context?): Int {
                runCatching {
                    val method = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", policyClass).apply { isAccessible = true }
                    return method.invoke(null, policy) as Int
                }
                val manager = context?.getSystemService(AudioManager::class.java) ?: error("no AudioManager")
                return AudioManager::class.java.getMethod("registerAudioPolicy", policyClass).invoke(manager, policy) as Int
            }

            fun unregister(policy: Any, context: Context?) {
                val policyClass = policy.javaClass
                for (name in listOf("unregisterAudioPolicyAsyncStatic", "unregisterAudioPolicyStatic")) {
                    val done = runCatching {
                        AudioManager::class.java.getDeclaredMethod(name, policyClass).apply { isAccessible = true }.invoke(null, policy)
                    }.isSuccess
                    if (done) return
                }
                runCatching {
                    val manager = context?.getSystemService(AudioManager::class.java) ?: return
                    AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass).invoke(manager, policy)
                }.onFailure { Log.w(TAG, "The audio policy could not be removed", it) }
            }
        }
    }

    private companion object {
        const val TAG = "ShellSound"
        const val CHUNK_FRAMES = 1024

        // AudioMix.ROUTE_FLAG_LOOP_BACK | ROUTE_FLAG_RENDER, hidden.
        const val ROUTE_FLAG_LOOP_BACK_RENDER = 3
    }
}
