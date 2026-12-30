package dev.fusetick.config;

import dev.fusetick.client.TrajectoryRenderer;
import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.trace.AutoCaptureController;
import dev.fusetick.trace.TraceManager;
import dev.fusetick.ui.FuseTickChat;
import dev.fusetick.ui.FuseTickChat.OptionChoice;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FuseTickConfigTest {

	@Test
	void persistsRenderAndAutoCaptureSettingsAcrossRestarts(@TempDir Path tempDir) {
		Path cfgFile = tempDir.resolve("config.json");
		Path tracesDir = tempDir.resolve("traces");
		Path salvosDir = tempDir.resolve("salvos");

		// First session: mutate every toggle & parameter
		FuseTickConfig cfg1 = new FuseTickConfig(cfgFile);
		TrajectoryRenderer renderer1 = new TrajectoryRenderer(tracesDir, salvosDir, cfg1);
		AutoCaptureController auto1 = new AutoCaptureController(new TraceManager(tracesDir), cfg1);

		assertEquals(RenderMode.TICK, renderer1.getMode());
		assertEquals(HudInfoMode.BRIEF, renderer1.getInfoMode());
		assertFalse(renderer1.isAutoEnabled());
		assertTrue(renderer1.isEmLabelsEnabled());
		assertFalse(auto1.isEnabled());

		renderer1.setMode(RenderMode.AXIS);
		renderer1.setInfoMode(HudInfoMode.DETAIL);
		renderer1.setAutoEnabled(true);
		renderer1.setEmLabelsEnabled(false);
		auto1.configure(15, 60, 900, 30);
		auto1.setEnabled(true, 100L);

		assertTrue(Files.isRegularFile(cfgFile), "config.json must be written on setting change");

		// Second session (simulated restart): reload from disk
		FuseTickConfig cfg2 = new FuseTickConfig(cfgFile);
		TrajectoryRenderer renderer2 = new TrajectoryRenderer(tracesDir, salvosDir, cfg2);
		AutoCaptureController auto2 = new AutoCaptureController(new TraceManager(tracesDir), cfg2);

		assertEquals(RenderMode.AXIS, renderer2.getMode());
		assertEquals(HudInfoMode.DETAIL, renderer2.getInfoMode());
		assertTrue(renderer2.isAutoEnabled());
		assertFalse(renderer2.isEmLabelsEnabled());
		assertTrue(auto2.isEnabled());
		assertEquals(AutoCaptureController.State.ARMED, auto2.getState());
		AutoCaptureController.Config reloaded = auto2.getConfig();
		assertEquals(15, reloaded.maxKeep());
		assertEquals(60, reloaded.waveGapGt());
		assertEquals(900, reloaded.maxDurationGt());
		assertEquals(30, reloaded.quietPreGt());
	}

	@Test
	void handlesCorruptedOrOutOfRangeConfigGracefully(@TempDir Path tempDir) throws Exception {
		Path badFile = tempDir.resolve("bad.json");
		Files.writeString(badFile, "{not valid json", StandardCharsets.UTF_8);
		FuseTickConfig cfgBad = new FuseTickConfig(badFile);
		assertEquals(FuseTickConfig.DEFAULT_RENDER, cfgBad.getRenderSettings());
		assertEquals(FuseTickConfig.DEFAULT_AUTO_CAPTURE, cfgBad.getAutoCaptureSettings());

		Path rangeFile = tempDir.resolve("range.json");
		Files.writeString(rangeFile, """
				{
				  "version": 1,
				  "render": { "mode": "unknown", "infoMode": "detail", "auto": true },
				  "autoCapture": { "enabled": true, "maxKeep": 999, "waveGapGt": -5, "maxDurationGt": 5, "quietPreGt": 5000 }
				}
				""", StandardCharsets.UTF_8);
		FuseTickConfig cfgRange = new FuseTickConfig(rangeFile);
		assertEquals(RenderMode.TICK, cfgRange.getRenderSettings().mode());
		assertEquals(HudInfoMode.DETAIL, cfgRange.getRenderSettings().infoMode());
		assertTrue(cfgRange.getRenderSettings().auto());
		assertEquals(100, cfgRange.getAutoCaptureSettings().maxKeep());
		assertEquals(1, cfgRange.getAutoCaptureSettings().waveGapGt());
		assertEquals(20, cfgRange.getAutoCaptureSettings().maxDurationGt());
		assertEquals(1200, cfgRange.getAutoCaptureSettings().quietPreGt());
	}

	@Test
	void buildsCarpetStyleOptionCardCleanly() {
		Component card = FuseTickChat.optionCard(
				"render.auto",
				"自动监测新轨迹并刷新 3D 渲染",
				List.of("render", "auto"),
				"on",
				ChatFormatting.GREEN,
				false,
				List.of(
						new OptionChoice("on", "/ftrender auto on", "开启", true),
						new OptionChoice("off", "/ftrender auto off", "关闭", false)
				),
				null
		);
		String plain = card.getString();
		assertTrue(plain.contains("render.auto"));
		assertTrue(plain.contains("[render], [auto]"));
		assertTrue(plain.contains("Current value: on (modified)"));
		assertTrue(plain.contains("Options: [ on  off ]"));
	}
}
