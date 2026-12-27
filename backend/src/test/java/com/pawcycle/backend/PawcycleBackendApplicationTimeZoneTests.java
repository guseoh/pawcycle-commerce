package com.pawcycle.backend;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DATETIME columns hold UTC, but JDBC binding goes through the JVM default zone. */
class PawcycleBackendApplicationTimeZoneTests {
  @TempDir Path directory;

  @Test
  void mainRunsInUtcEvenWhenTheMachineIsInSeoul() throws Exception {
    Path arguments = directory.resolve("classpath.args");
    Files.writeString(arguments, "-cp\n\"" + System.getProperty("java.class.path").replace('\\', '/') + "\"\n");
    Path output = directory.resolve("output.txt");
    Process process = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Duser.timezone=Asia/Seoul", "@" + arguments, Launcher.class.getName())
        .redirectErrorStream(true).redirectOutput(output.toFile()).start();
    try {
      assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    } finally {
      process.destroyForcibly();
    }
    assertThat(Files.readString(output, StandardCharsets.UTF_8))
        .contains("before=Asia/Seoul", "after=UTC");
  }

  /** A non-web run without a maintenance request exits before any Spring context or database access. */
  static final class Launcher {
    public static void main(String[] args) {
      System.out.println("before=" + TimeZone.getDefault().getID());
      Runtime.getRuntime().addShutdownHook(
          new Thread(() -> System.out.println("after=" + TimeZone.getDefault().getID())));
      PawcycleBackendApplication.main(new String[] {"--spring.main.web-application-type=none"});
    }
  }
}
