// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

/** What travels in the built plugin jar: licences and notices, relocation, the descriptor. */
class JarIT {

  static JarFile jar() throws Exception {
    return new JarFile(System.getProperty("plugin.jar"));
  }

  static String text(JarFile j, String name) throws Exception {
    var e = j.getJarEntry(name);
    assertThat(e).as(name + " in the jar").isNotNull();
    try (var in = j.getInputStream(e)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void licenceTextsAndNoticesTravelInTheJar() throws Exception {
    try (JarFile j = jar()) {
      assertThat(text(j, "META-INF/LICENSE")).contains("Apache License").contains("Version 2.0");
      String notice = text(j, "META-INF/NOTICE");
      assertThat(notice)
          .contains("Copyright 2026 Luumo Factory Limited")
          .contains("Pi4J 4.0.2")
          .contains("This product includes software developed at: The Pi4J Project")
          .contains("SLF4J")
          .contains("GNU C Library");
      assertThat(text(j, "META-INF/LICENSES/pi4j-Apache-2.0.txt")).contains("Apache License");
      assertThat(text(j, "META-INF/LICENSES/pi4j-NOTICE.txt")).contains("The Pi4J Project");
      assertThat(text(j, "META-INF/LICENSES/slf4j-MIT.txt"))
          .contains("Permission is hereby granted");
    }
  }

  @Test
  void bundledLibrariesAreRelocatedAndTheMockIsNotShipped() throws Exception {
    try (JarFile j = jar()) {
      List<String> names = Collections.list(j.entries()).stream().map(e -> e.getName()).toList();
      assertThat(names).noneMatch(n -> n.startsWith("com/pi4j/") || n.startsWith("org/slf4j/"));
      assertThat(names).noneMatch(n -> n.contains("/mock/") || n.contains("Mock"));
      assertThat(names).noneMatch(n -> n.endsWith(".so") || n.endsWith("module-info.class"));
      assertThat(names)
          .anyMatch(n -> n.startsWith("com/modcron/nodes/gpio/shaded/pi4j/plugin/ffm/"));
      assertThat(names)
          .contains("META-INF/modcron/node-types", "META-INF/modcron/node-api-version");
    }
  }

  @Test
  void theDescriptorSaysWhatThePluginIsAndThatItNeedsNativeAccess() throws Exception {
    try (JarFile j = jar()) {
      var a = j.getManifest().getMainAttributes();
      assertThat(a.getValue("Modcron-Plugin-Id")).isEqualTo("modcron-nodes-gpio");
      assertThat(a.getValue("Modcron-Plugin-Repository")).isEqualTo("modcron/modcron-nodes-gpio");
      assertThat(a.getValue("Modcron-Plugin-Native-Access")).isEqualTo("true");
      assertThat(a.getValue("Modcron-Node-API-Version")).isNull();
    }
  }
}
