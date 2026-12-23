package com.streamhub.transcoder;

import com.streamhub.transcoder.service.Ffmpeg;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FfmpegTest {
    @Test
    void killsAndReapsTimedOutProcess(@TempDir Path temp) throws IOException {
        Path executable = temp.resolve("slow-encoder");
        Files.writeString(executable, "#!/bin/sh\necho $$ > pid\nexec sleep 30\n");
        assertThat(executable.toFile().setExecutable(true, true)).isTrue();
        Ffmpeg ffmpeg = new Ffmpeg(executable.toString(), "ffprobe", Duration.ofSeconds(1));
        assertThatThrownBy(() -> ffmpeg.encode(temp)).isInstanceOf(IOException.class)
                .hasMessageContaining("timed out");
        long pid = Long.parseLong(Files.readString(temp.resolve("pid")).strip());
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)).isFalse();
    }

    @Test
    void keepsOnlySanitizedTailEvenWhenStderrExceedsPipeCapacity(@TempDir Path temp) throws IOException {
        Path executable = temp.resolve("noisy-encoder");
        Files.writeString(executable, """
                #!/bin/sh
                echo 'discard this prefix' >&2
                head -c 131072 /dev/zero | tr '\\000' x >&2
                echo ' corrupt stream https://example.test/?token=secret' >&2
                echo 'last diagnostic' >&2
                exit 9
                """);
        assertThat(executable.toFile().setExecutable(true, true)).isTrue();
        Ffmpeg ffmpeg = new Ffmpeg(executable.toString(), "ffprobe", Duration.ofSeconds(5));
        assertThatThrownBy(() -> ffmpeg.encode(temp)).isInstanceOf(IOException.class)
                .hasMessageContaining("code 9").hasMessageContaining("corrupt stream")
                .hasMessageContaining("last diagnostic").hasMessageNotContaining("discard this prefix")
                .hasMessageNotContaining("secret").hasMessageNotContaining("\n");
    }

    @Test
    void rejectsTimeoutOutsideLeaseBudget() {
        for (Duration timeout : new Duration[]{Duration.ZERO, Duration.ofMinutes(31)}) {
            assertThatThrownBy(() -> new Ffmpeg("ffmpeg", "ffprobe", timeout))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
