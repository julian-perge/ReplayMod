package com.replaymod.core;

import com.mojang.blaze3d.platform.NativeImage;
import com.replaymod.core.events.PreRenderCallback;
import com.replaymod.recording.ReplayModRecording;
import com.replaymod.render.RenderSettings;
import com.replaymod.render.rendering.VideoRenderer;
import com.replaymod.replay.ReplayHandler;
import com.replaymod.replay.ReplayModReplay;
import com.replaymod.replay.gui.screen.GuiReplayViewer;
import com.replaymod.replaystudio.pathing.path.Path;
import com.replaymod.replaystudio.pathing.path.Timeline;
import com.replaymod.replaystudio.pathing.serialize.TimelineSerialization;
import com.replaymod.simplepathing.ReplayModSimplePathing;
import com.replaymod.simplepathing.SPTimeline;
import de.johni0702.minecraft.gui.utils.EventRegistrations;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.stream.Stream;

/**
 * Drives one recording, one replay and one render without any input, so that scripts/neoforge-smoke.sh can check
 * the mod in a real client. It only runs when the JVM property {@code replaymod.smokeTest} names an output folder.
 */
public class SmokeTest extends EventRegistrations {
    public static final String PROPERTY = "replaymod.smokeTest";

    private static final Logger LOGGER = LogManager.getLogger("replaymod/smoke");
    private static final long RECORD_MILLIS = 10_000;
    private static final int VIDEO_MILLIS = 6_000;

    private enum Step {
        WAIT_FOR_TITLE, WAIT_FOR_WORLD, SETTLE_IN_WORLD, RECORD, WAIT_FOR_SAVE, SHOW_VIEWER, WAIT_FOR_REPLAY,
        SHOW_REPLAY, RENDER, DONE
    }

    private final Minecraft mc = Minecraft.getInstance();
    private final ReplayMod core;
    private final File outputDir;
    private final String ffmpeg;
    // A client with a large mod pack needs minutes to reach the title screen.
    private final long stepTimeoutMillis = Long.getLong(PROPERTY + ".stepTimeoutSeconds", 180L) * 1000;

    private Step step = Step.WAIT_FOR_TITLE;
    private long stepStart = System.currentTimeMillis();
    private volatile long lastProgress = System.currentTimeMillis();
    private double startX, startY, startZ, endX, endY, endZ;
    private float startYaw;
    private File recording;
    private long recordingSize = -1;
    private boolean failed;
    private boolean inStep;

    { on(PreRenderCallback.EVENT, this::onFrame); }

    public SmokeTest(ReplayMod core, File outputDir) {
        this.core = core;
        this.outputDir = outputDir;
        this.ffmpeg = System.getProperty(PROPERTY + ".ffmpeg", "ffmpeg");
        outputDir.mkdirs();

        // The rename dialog would hold the recording back until someone clicks "Done".
        core.getSettingsRegistry().set(com.replaymod.recording.Setting.RENAME_DIALOG, false);

        Thread watchdog = new Thread(this::watch, "replaymod-smoke-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private void onFrame() {
        // Some steps render frames themselves, for example the disconnect. Those frames must not run a step again.
        if (failed || inStep || step == Step.DONE) {
            return;
        }
        inStep = true;
        try {
            runStep();
        } catch (Throwable t) {
            fail(t);
        } finally {
            inStep = false;
        }
    }

    private void runStep() throws Exception {
        long elapsed = System.currentTimeMillis() - stepStart;
        switch (step) {
            case WAIT_FOR_TITLE:
                if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && elapsed > 3_000) {
                    LevelSettings settings = new LevelSettings("smoke", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                            true, new GameRules(), WorldDataConfiguration.DEFAULT);
                    mc.createWorldOpenFlows().createFreshLevel("smoke", settings,
                            new WorldOptions(20261201L, true, false), WorldPresets::createNormalWorldDimensions,
                            mc.screen);
                    next(Step.WAIT_FOR_WORLD);
                }
                break;
            case WAIT_FOR_WORLD:
                if (mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null) {
                    next(Step.SETTLE_IN_WORLD);
                }
                break;
            case SETTLE_IN_WORLD:
                if (elapsed > 4_000) {
                    if (ReplayModRecording.instance.getConnectionEventHandler().getPacketListener() == null) {
                        throw new IllegalStateException("The recording did not start.");
                    }
                    LocalPlayer player = mc.player;
                    player.connection.sendCommand("time set noon");
                    player.connection.sendCommand("weather clear");
                    startX = player.getX();
                    startY = player.getY();
                    startZ = player.getZ();
                    startYaw = player.getYRot();
                    next(Step.RECORD);
                }
                break;
            case RECORD:
                if (elapsed < RECORD_MILLIS) {
                    // Walk in a wide curve, so that the replay shows a player who moves.
                    mc.options.keyUp.setDown(true);
                    mc.player.setYRot(startYaw + elapsed * 0.018f);
                } else {
                    mc.options.keyUp.setDown(false);
                    endX = mc.player.getX();
                    endY = mc.player.getY();
                    endZ = mc.player.getZ();
                    // The same calls as the "Save and Quit to Title" button of the pause screen.
                    mc.level.disconnect();
                    mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                    mc.setScreen(new TitleScreen());
                    next(Step.WAIT_FOR_SAVE);
                }
                break;
            case WAIT_FOR_SAVE:
                if (elapsed > 2_000 && isRecordingSaved()) {
                    LOGGER.info("[smoke] recording saved: {}", recording);
                    new GuiReplayViewer(ReplayModReplay.instance).display();
                    next(Step.SHOW_VIEWER);
                }
                break;
            case SHOW_VIEWER:
                if (elapsed > 3_000) {
                    screenshot("viewer-list.png");
                    ReplayModReplay.instance.startReplay(recording);
                    next(Step.WAIT_FOR_REPLAY);
                }
                break;
            case WAIT_FOR_REPLAY: {
                ReplayHandler handler = ReplayModReplay.instance.getReplayHandler();
                if (handler != null && mc.level != null && mc.player != null && mc.getOverlay() == null
                        && handler.getReplaySender().currentTimeStamp() > 3_000) {
                    // Look at the recorded player from behind and above.
                    double[] camera = cameraAt(startX - 6, startY + 5, startZ - 6, startX, startY, startZ);
                    handler.getCameraEntity().setCameraPosition(camera[0], camera[1], camera[2]);
                    handler.getCameraEntity().setCameraRotation((float) camera[3], (float) camera[4], 0);
                    next(Step.SHOW_REPLAY);
                }
                break;
            }
            case SHOW_REPLAY:
                if (elapsed > 2_000) {
                    screenshot("viewer.png");
                    next(Step.RENDER);
                    // The render blocks until the video is complete, so it must not run inside the frame callback.
                    core.runLaterWithoutLock(() -> {
                        try {
                            render();
                        } catch (Throwable t) {
                            fail(t);
                        }
                    });
                }
                break;
            default:
                break;
        }
    }

    private boolean isRecordingSaved() throws IOException {
        java.nio.file.Path replayFolder = core.folders.getReplayFolder();
        try (Stream<java.nio.file.Path> inProgress = Files.list(core.folders.getRecordingFolder())) {
            if (inProgress.findAny().isPresent()) {
                return false;
            }
        }
        File[] replays = replayFolder.toFile().listFiles((dir, name) -> name.endsWith(".mcpr"));
        if (replays == null || replays.length == 0) {
            return false;
        }
        // Two checks with the same size, one frame apart at least, show that the file is complete.
        boolean stable = replays[0].equals(recording) && replays[0].length() == recordingSize;
        recording = replays[0];
        recordingSize = replays[0].length();
        return stable && recordingSize > 0;
    }

    private void render() throws Throwable {
        ReplayHandler handler = ReplayModReplay.instance.getReplayHandler();
        SPTimeline spTimeline = ReplayModSimplePathing.instance.getCurrentTimeline();
        double[] from = cameraAt(startX - 6, startY + 5, startZ - 6, startX, startY, startZ);
        double[] to = cameraAt(endX + 8, endY + 9, endZ + 8, endX, endY, endZ);
        spTimeline.addPositionKeyframe(0, from[0], from[1], from[2], (float) from[3], (float) from[4], 0, -1);
        spTimeline.addPositionKeyframe(VIDEO_MILLIS, to[0], to[1], to[2], (float) to[3], (float) to[4], 0, -1);
        // The video shows the end of the recording. At its start, the client still waits for most chunks.
        int videoStart = Math.max(0, handler.getReplayDuration() - VIDEO_MILLIS - 1_000);
        spTimeline.addTimeKeyframe(0, videoStart);
        spTimeline.addTimeKeyframe(VIDEO_MILLIS, videoStart + VIDEO_MILLIS);

        // The same copy of the timeline as GuiPathing.preparePathsForPlayback makes.
        TimelineSerialization serialization = new TimelineSerialization(spTimeline, null);
        String serialized = serialization.serialize(Collections.singletonMap("", spTimeline.getTimeline()));
        Timeline timeline = serialization.deserialize(serialized).get("");
        timeline.getPaths().forEach(Path::updateAll);

        File video = new File(outputDir, "render.mp4");
        RenderSettings settings = new RenderSettings(
                RenderSettings.RenderMethod.DEFAULT,
                RenderSettings.EncodingPreset.MP4_CUSTOM,
                1280, 720, 30, 10 << 20,
                video,
                true, false, false, false, false,
                null, 360, 180, false, false, false,
                RenderSettings.AntiAliasing.NONE,
                ffmpeg,
                RenderSettings.EncodingPreset.MP4_CUSTOM.getValue(),
                false
        );
        LOGGER.info("[smoke] rendering to {}", video);
        boolean complete = new VideoRenderer(settings, handler, timeline).renderVideo();
        if (!complete) {
            throw new IllegalStateException("The render stopped before the end of the camera path.");
        }
        // A user leaves the replay before the client stops. A replay which is still open leaves its temporary
        // files behind, and the next start then offers to recover it.
        handler.endReplay();
        writeResult(true, "recording=" + recording.getAbsolutePath());
        next(Step.DONE);
        mc.stop();
    }

    // Returns x, y, z, yaw and pitch of a camera which looks at the target. Trees can stand at the wanted position,
    // so the camera goes above the highest block there.
    private double[] cameraAt(double x, double y, double z, double targetX, double targetY, double targetZ) {
        int top = mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z));
        y = Math.max(y, top + 3);
        double dx = targetX - x;
        double dy = targetY + 1 - y;
        double dz = targetZ - z;
        double yaw = Math.toDegrees(Math.atan2(dz, dx)) - 90;
        double pitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return new double[]{x, y, z, yaw, pitch};
    }

    private void screenshot(String name) throws IOException {
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(new File(outputDir, name));
        }
        LOGGER.info("[smoke] screenshot {}", name);
    }

    private void next(Step next) {
        LOGGER.info("[smoke] {} -> {}", step, next);
        step = next;
        stepStart = System.currentTimeMillis();
        lastProgress = stepStart;
    }

    private void fail(Throwable t) {
        failed = true;
        LOGGER.error("[smoke] failed in step {}", step, t);
        StringWriter stack = new StringWriter();
        t.printStackTrace(new PrintWriter(stack));
        writeResult(false, "step=" + step + "\n" + stack);
        mc.stop();
    }

    private void writeResult(boolean ok, String details) {
        try {
            Files.write(new File(outputDir, "result.txt").toPath(),
                    ((ok ? "PASS" : "FAIL") + "\n" + details + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            LOGGER.error("[smoke] cannot write the result file", e);
        }
    }

    // A hung client would block the script forever, so this thread ends the JVM when one step takes too long.
    private void watch() {
        while (step != Step.DONE && !failed) {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                return;
            }
            if (System.currentTimeMillis() - lastProgress > stepTimeoutMillis) {
                StringBuilder dump = new StringBuilder("step=" + step + "\nTimeout. Threads:\n");
                Thread.getAllStackTraces().forEach((thread, stack) -> {
                    dump.append(thread.getName()).append('\n');
                    for (StackTraceElement element : stack) {
                        dump.append("    at ").append(element).append('\n');
                    }
                });
                LOGGER.error("[smoke] {}", dump);
                writeResult(false, dump.toString());
                Runtime.getRuntime().halt(3);
            }
        }
    }
}
