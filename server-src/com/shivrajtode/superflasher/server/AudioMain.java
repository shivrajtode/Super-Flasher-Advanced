package com.shivrajtode.superflasher.server;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Looper;
import java.io.BufferedOutputStream;
import java.io.FileWriter;
import java.lang.reflect.Method;
/**
 * Tiny audio forwarder run on the OTHER phone via app_process (shell uid).
 * vc50: DUPLICATION first (Android 13+): playback capture via hidden
 * audiopolicy APIs with ROUTE_FLAG_LOOP_BACK_RENDER, so sound keeps
 * playing on the other phone AND comes here (same route scrcpy
 * --audio-dup uses). Apps can opt out of playback capture.
 * Fallback: REMOTE_SUBMIX (Android 11+), which captures everything
 * but mutes the other phone itself.
 * Writes raw PCM 48kHz stereo 16-bit to stdout; mode to a file so the
 * app can tell the user honestly which route is active.
 */
public final class AudioMain {
    private static AudioFormat format() {
        return new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48000)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build();
    }
    private static void writeMode(String mode) {
        try (FileWriter w = new FileWriter("/data/local/tmp/sf-audio-mode.txt")) {
            w.write(mode);
        } catch (Throwable ignored) {}
        System.err.println("SF_AUDIO_MODE " + mode);
    }
    private static Context shellContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        final Context base = (Context) at.getMethod("getSystemContext").invoke(thread);
        return new ContextWrapper(base) {
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public Context getApplicationContext() { return this; }
            @Override public android.content.AttributionSource getAttributionSource() {
                return new android.content.AttributionSource.Builder(
                    android.os.Process.SHELL_UID)
                    .setPackageName("com.android.shell").build();
            }
        };
    }
    /** Android 13+ duplication: capture + keep playing on device. */
    private static AudioRecord createDupRecord() throws Exception {
        Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();
        int mixRole = ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null);
        ruleBuilderClass.getMethod("setTargetMixRole", int.class)
            .invoke(ruleBuilder, mixRole);
        int matchUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null);
        Method addRule = ruleBuilderClass.getMethod("addMixRule", int.class, Object.class);
        int[] usages = {
            AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_NOTIFICATION,
            AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.USAGE_NOTIFICATION_EVENT,
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
            AudioAttributes.USAGE_ASSISTANT, AudioAttributes.USAGE_UNKNOWN,
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
        };
        for (int usage : usages) {
            addRule.invoke(ruleBuilder, matchUsage,
                new AudioAttributes.Builder().setUsage(usage).build());
        }
        try {
            ruleBuilderClass.getMethod("voiceCommunicationCaptureAllowed", boolean.class)
                .invoke(ruleBuilder, true);
        } catch (Throwable ignored) {}
        Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);
        Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
        Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
        mixBuilderClass.getMethod("setFormat", AudioFormat.class)
            .invoke(mixBuilder, format());
        int route = mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null);
        mixBuilderClass.getMethod("setRouteFlags", int.class).invoke(mixBuilder, route);
        Object mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);
        Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
        Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
        Object policyBuilder = policyBuilderClass.getConstructor(Context.class)
            .newInstance(shellContext());
        policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
        Object policy = policyBuilderClass.getMethod("build").invoke(policyBuilder);
        Method register = AudioManager.class
            .getDeclaredMethod("registerAudioPolicyStatic", policyClass);
        register.setAccessible(true);
        int result = (int) register.invoke(null, policy);
        if (result != 0) throw new RuntimeException("registerAudioPolicy=" + result);
        return (AudioRecord) policyClass.getMethod("createAudioRecordSink", mixClass)
            .invoke(policy, mix);
    }
    private static AudioRecord createSubmixRecord() {
        int min = AudioRecord.getMinBufferSize(48000,
            AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return null;
        return new AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(format())
            .setBufferSizeInBytes(Math.max(min, 16384))
            .build();
    }
    public static void main(String[] args) {
        try { Looper.prepareMainLooper(); } catch (Throwable ignored) {}
        AudioRecord rec = null;
        String mode = "submix";
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                rec = createDupRecord();
                if (rec != null && rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    mode = "dup";
                } else {
                    if (rec != null) { try { rec.release(); } catch (Throwable i) {} }
                    rec = null;
                }
            } catch (Throwable t) {
                System.err.println("SF_AUDIO_DUP_FAIL " + t);
                rec = null;
            }
        }
        if (rec == null) {
            try { rec = createSubmixRecord(); mode = "submix"; }
            catch (Throwable t) { System.err.println("SF_AUDIO_FAIL build " + t); return; }
        }
        if (rec == null || rec.getState() != AudioRecord.STATE_INITIALIZED) {
            System.err.println("SF_AUDIO_FAIL state=" +
                (rec == null ? -1 : rec.getState()));
            writeMode("fail");
            return;
        }
        try {
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                System.err.println("SF_AUDIO_FAIL recordingState=" +
                    rec.getRecordingState());
                writeMode("fail");
                return;
            }
            writeMode(mode);
            BufferedOutputStream out = new BufferedOutputStream(System.out, 16384);
            byte[] buf = new byte[3840]; // 20ms of 48k stereo s16
            while (true) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) { out.write(buf, 0, n); out.flush(); }
                else if (n < 0) { System.err.println("SF_AUDIO_FAIL read=" + n); break; }
            }
        } catch (Throwable t) {
            System.err.println("SF_AUDIO_FAIL " + t);
        } finally {
            try { rec.stop(); } catch (Throwable ignored) {}
            try { rec.release(); } catch (Throwable ignored) {}
        }
    }
}
