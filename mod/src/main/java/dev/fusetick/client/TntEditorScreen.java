package dev.fusetick.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fusetick.network.TntEditPayloads;
import dev.fusetick.tnt.TntManipulator;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import java.math.BigDecimal;

/**
 * Lightweight creative-mode editor popup for inspecting and directly mutating
 * a live {@code PrimedTnt} entity's double-precision position, velocity, and fuse,
 * as well as cloning N copies or deleting the target stack.
 */
public final class TntEditorScreen extends Screen {
	private static final int PANEL_W = 316;
	private static final int PANEL_H = 198;

	private final int entityId;
	private final double initX, initY, initZ;
	private final double initVx, initVy, initVz;
	private final int initFuse;
	private final int stackedCount;

	private EditBox xBox, yBox, zBox;
	private EditBox vxBox, vyBox, vzBox;
	private EditBox fuseBox;
	private EditBox cloneCountBox;
	private Button scopeButton;

	private boolean applyToStack;
	private String statusError = "";

	public TntEditorScreen(TntEditPayloads.TntEditorOpen data) {
		super(Component.literal("TNT 实体编辑"));
		this.entityId = data.entityId();
		this.initX = data.x();
		this.initY = data.y();
		this.initZ = data.z();
		this.initVx = data.vx();
		this.initVy = data.vy();
		this.initVz = data.vz();
		this.initFuse = data.fuse();
		this.stackedCount = Math.max(1, data.stackedCount());
		this.applyToStack = this.stackedCount > 1;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		int left = (this.width - PANEL_W) / 2;
		int top = (this.height - PANEL_H) / 2;
		int fieldX = left + 50;
		int colW = 82;
		int gap = 4;

		// Row 1: Position (X, Y, Z)
		int row1Y = top + 34;
		this.xBox = createNumericBox(fieldX, row1Y, colW, "X", formatDouble(initX));
		this.yBox = createNumericBox(fieldX + colW + gap, row1Y, colW, "Y", formatDouble(initY));
		this.zBox = createNumericBox(fieldX + (colW + gap) * 2, row1Y, colW, "Z", formatDouble(initZ));

		// Row 2: Velocity (Vx, Vy, Vz) + Zero button
		int row2Y = top + 64;
		int velW = 68;
		this.vxBox = createNumericBox(fieldX, row2Y, velW, "Vx", formatDouble(initVx));
		this.vyBox = createNumericBox(fieldX + velW + gap, row2Y, velW, "Vy", formatDouble(initVy));
		this.vzBox = createNumericBox(fieldX + (velW + gap) * 2, row2Y, velW, "Vz", formatDouble(initVz));
		addRenderableWidget(Button.builder(Component.literal("清零"), btn -> {
			vxBox.setValue("0");
			vyBox.setValue("0");
			vzBox.setValue("0");
			statusError = "";
		}).bounds(fieldX + (velW + gap) * 3, row2Y, 38, 18).build());

		// Row 3: Fuse + Stack scope toggle (when >1 TNT stacked at same pos)
		int row3Y = top + 94;
		this.fuseBox = createNumericBox(fieldX, row3Y, 68, "Fuse", String.valueOf(initFuse));
		if (stackedCount > 1) {
			this.scopeButton = addRenderableWidget(Button.builder(scopeButtonLabel(), btn -> {
				this.applyToStack = !this.applyToStack;
				btn.setMessage(scopeButtonLabel());
			}).bounds(fieldX + 76, row3Y, 178, 18).build());
		}

		// Row 4: Clone +N copies
		int row4Y = top + 124;
		this.cloneCountBox = createNumericBox(fieldX, row4Y, 68, "复制数", "1");
		addRenderableWidget(Button.builder(Component.literal("+ 复制同参 TNT"), btn -> submitAction(TntEditPayloads.ACTION_CLONE))
				.bounds(fieldX + 76, row4Y, 120, 18).build());

		// Row 5: Apply / Delete / Close
		int row5Y = top + PANEL_H - 30;
		addRenderableWidget(Button.builder(Component.literal("保存应用"), btn -> submitAction(TntEditPayloads.ACTION_APPLY))
				.bounds(left + 12, row5Y, 96, 20).build());
		addRenderableWidget(Button.builder(Component.literal("删除 TNT"), btn -> submitDelete())
				.bounds(left + 114, row5Y, 90, 20).build());
		addRenderableWidget(Button.builder(Component.literal("关闭"), btn -> onClose())
				.bounds(left + 210, row5Y, 94, 20).build());

		setInitialFocus(this.vxBox);
	}

	private Component scopeButtonLabel() {
		return applyToStack
				? Component.literal("作用范围: 同位全部 ×" + stackedCount)
				: Component.literal("作用范围: 仅当前 1 颗");
	}

	private EditBox createNumericBox(int x, int y, int w, String label, String initialValue) {
		EditBox box = new EditBox(this.font, x, y, w, 18, Component.literal(label));
		box.setMaxLength(64);
		box.setValue(initialValue);
		box.setResponder(v -> statusError = "");
		return addRenderableWidget(box);
	}

	private void submitAction(int action) {
		try {
			double x = parseFiniteDouble(xBox.getValue(), "X");
			double y = parseFiniteDouble(yBox.getValue(), "Y");
			double z = parseFiniteDouble(zBox.getValue(), "Z");
			double vx = parseFiniteDouble(vxBox.getValue(), "Vx");
			double vy = parseFiniteDouble(vyBox.getValue(), "Vy");
			double vz = parseFiniteDouble(vzBox.getValue(), "Vz");
			int fuse = parseIntInRange(fuseBox.getValue(), "Fuse", TntManipulator.MIN_FUSE, TntManipulator.MAX_FUSE);
			int cloneCount = action == TntEditPayloads.ACTION_CLONE
					? parseIntInRange(cloneCountBox.getValue(), "复制数量", TntManipulator.MIN_COUNT, TntManipulator.MAX_GUI_CLONE_COUNT)
					: 1;

			ClientPlayNetworking.send(new TntEditPayloads.TntEditAction(
					action,
					entityId,
					x, y, z,
					vx, vy, vz,
					fuse,
					cloneCount,
					applyToStack
			));
			onClose();
		} catch (IllegalArgumentException e) {
			statusError = e.getMessage();
		}
	}

	private void submitDelete() {
		ClientPlayNetworking.send(new TntEditPayloads.TntEditAction(
				TntEditPayloads.ACTION_DELETE,
				entityId,
				initX, initY, initZ,
				initVx, initVy, initVz,
				initFuse,
				1,
				applyToStack
		));
		onClose();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
			submitAction(TntEditPayloads.ACTION_APPLY);
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float partialTick) {
		int left = (this.width - PANEL_W) / 2;
		int top = (this.height - PANEL_H) / 2;

		// Soft obsidian card matching FuseTick tactical HUD
		gui.fill(left + 3, top + 3, left + PANEL_W + 3, top + PANEL_H + 3, 0x60000000);
		gui.fill(left, top, left + PANEL_W, top + PANEL_H, 0xE60D1117);
		gui.fill(left, top, left + PANEL_W, top + 2, 0xFF00E5FF);
		gui.fill(left, top + 2, left + 1, top + PANEL_H, 0x4494A3B8);
		gui.fill(left + PANEL_W - 1, top + 2, left + PANEL_W, top + PANEL_H, 0x4494A3B8);
		gui.fill(left, top + PANEL_H - 1, left + PANEL_W, top + PANEL_H, 0x4494A3B8);
		gui.fill(left + 8, top + 24, left + PANEL_W - 8, top + 25, 0x26FFFFFF);

		// Header
		gui.text(this.font, "TNT 实体编辑  #" + entityId, left + 12, top + 9, 0xFF00E5FF, true);
		String badge = stackedCount > 1 ? ("同位 ×" + stackedCount) : "单颗";
		int bw = this.font.width(badge) + 8;
		int bx = left + PANEL_W - 12 - bw;
		gui.fill(bx, top + 7, bx + bw, top + 19, 0x28FFFFFF);
		gui.text(this.font, badge, bx + 4, top + 9, 0xFFF0F6FC, true);

		// Row labels
		gui.text(this.font, "位置", left + 14, top + 39, 0xFF8B9BB4, true);
		gui.text(this.font, "速度", left + 14, top + 69, 0xFF8B9BB4, true);
		gui.text(this.font, "引信", left + 14, top + 99, 0xFF8B9BB4, true);
		gui.text(this.font, "复制", left + 14, top + 129, 0xFF8B9BB4, true);

		// Validation error or hint
		if (statusError != null && !statusError.isEmpty()) {
			gui.text(this.font, statusError, left + 14, top + 150, 0xFFFF5555, true);
		} else {
			gui.text(this.font, "Enter 保存 · Esc 取消 · 建议配合 /tick freeze 精调", left + 14, top + 150, 0xFF64748B, true);
		}

		super.extractRenderState(gui, mouseX, mouseY, partialTick);
	}

	private static double parseFiniteDouble(String raw, String field) {
		try {
			double v = Double.parseDouble(raw.trim());
			if (!Double.isFinite(v)) {
				throw new IllegalArgumentException(field + " 必须是有限数值");
			}
			return v;
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(field + " 格式无效: " + raw);
		}
	}

	private static int parseIntInRange(String raw, String field, int min, int max) {
		try {
			int v = Integer.parseInt(raw.trim());
			if (v < min || v > max) {
				throw new IllegalArgumentException(field + " 需在 [" + min + ", " + max + "] 范围内");
			}
			return v;
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(field + " 必须是整数: " + raw);
		}
	}

	private static String formatDouble(double v) {
		if (!Double.isFinite(v) || Math.abs(v) < 1e-12) {
			return "0";
		}
		return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
	}
}
