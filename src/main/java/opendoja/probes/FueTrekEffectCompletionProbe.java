package opendoja.probes;

import opendoja.audio.mld.fuetrek.FueTrekSamplerProvider;

import opendoja.audio.mld.*;
import java.nio.file.Files;
import java.nio.file.Path;

/** Real effect fixtures: terminal events after tails, exactly once per reset, and continuing cue loops. */
public final class FueTrekEffectCompletionProbe {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Expected finite effect files; last file must contain a cue loop");
        for (String name : args) {
            MLD mld = new MLD(Files.readAllBytes(Path.of(name)));
            MLDPlayer player = new MLDPlayer(mld, new FueTrekSamplerProvider(), 32000);
            player.setPlaybackEventsEnabled(true);
            player.setLoopEnabled(false);
            long frames = complete(player);
            player.reset();
            check(complete(player) == frames, "Reset changed effect duration: " + name);
        }
        MLD loop = new MLD(Files.readAllBytes(Path.of(args[args.length - 1])));
        check(Double.isInfinite(loop.getDuration(false)), "Last fixture has no infinite cue loop");
        MLDPlayer player = new MLDPlayer(loop, new FueTrekSamplerProvider(), 32000);
        player.setPlaybackEventsEnabled(true);
        player.setLoopEnabled(true);
        float[] buffer = new float[2048];
        int loops = 0;
        for (long frames = 0; frames < 32000 * 4;) {
            int count = player.render(buffer, 0, 1024);
            check(count >= 0, "Cue-looping effect completed");
            for (MLDPlayerEvent event : player.getEvents()) {
                check(event.type != MLDPlayer.EVENT_END, "Cue loop delivered a terminal event");
                if (event.type == MLDPlayer.EVENT_LOOP) loops++;
            }
            frames += count;
        }
        check(loops >= 2 && !player.isFinished(), "Cue loop stopped progressing");
        System.out.println("fuetrek-effect-completion-probe-ok files=" + args.length + " loops=" + loops);
    }

    private static long complete(MLDPlayer player) {
        float[] buffer = new float[2048];
        int ends = 0, calls = 0;
        long frames = 0;
        boolean finished = false, audible = false;
        while (frames < 32000 * 20 && calls++ < 50000) {
            int count = player.render(buffer, 0, 1024);
            for (int i = 0; i < Math.max(0, count) * 2; i++) audible |= buffer[i] != 0;
            for (MLDPlayerEvent event : player.getEvents()) if (event.type == MLDPlayer.EVENT_END) ends++;
            if (count < 0) { finished = true; break; }
            frames += count;
        }
        check(audible && finished && player.isFinished(), "Effect did not play and complete");
        check(ends == 1, "Expected exactly one terminal event, got " + ends);
        for (int i = 0; i < 3; i++) {
            check(player.render(buffer, 0, 1024) < 0, "Completed player resumed without reset");
            for (MLDPlayerEvent event : player.getEvents())
                check(event.type != MLDPlayer.EVENT_END, "Terminal event repeated after consumption");
        }
        return frames;
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
