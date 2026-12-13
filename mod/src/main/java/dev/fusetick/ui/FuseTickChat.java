package dev.fusetick.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;

/**
 * Carpet-inspired chat formatting utilities for FuseTick:
 * clean brand prefixes, color-coded badges, and interactive clickable option cards.
 */
public final class FuseTickChat {
	private FuseTickChat() {}

	public record OptionChoice(String label, String command, String hoverText, boolean active) {}

	public static MutableComponent prefix() {
		return Component.literal("FuseTick").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
				.append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY));
	}

	public static MutableComponent renderPrefix() {
		return Component.literal("FuseTick").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
				.append(Component.literal(" Render").withStyle(ChatFormatting.GRAY))
				.append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY));
	}

	public static MutableComponent autoPrefix() {
		return Component.literal("FuseTick").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
				.append(Component.literal(" Auto").withStyle(ChatFormatting.YELLOW))
				.append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY));
	}

	public static MutableComponent error(String message) {
		return Component.literal("FuseTick").withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
				.append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY))
				.append(Component.literal(message).withStyle(ChatFormatting.RED));
	}

	public static MutableComponent renderError(String message) {
		return Component.literal("FuseTick").withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
				.append(Component.literal(" Render").withStyle(ChatFormatting.GRAY))
				.append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY))
				.append(Component.literal(message).withStyle(ChatFormatting.RED));
	}

	public static MutableComponent coloredDotBadge(String label, int argbColor) {
		int rgb = argbColor & 0xFFFFFF;
		return Component.literal("● " + label).withStyle(style -> style.withColor(rgb).withBold(true));
	}

	public static MutableComponent kv(String key, String value, ChatFormatting valueColor) {
		return Component.literal(key + "=").withStyle(ChatFormatting.GRAY)
				.append(Component.literal(value).withStyle(valueColor));
	}

	public static MutableComponent sep() {
		return Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY);
	}

	public static MutableComponent stateValue(String value, boolean positive) {
		return Component.literal(value).withStyle(
				positive ? ChatFormatting.GREEN : ChatFormatting.RED,
				ChatFormatting.BOLD
		);
	}

	public static MutableComponent runButton(String label, String command, String hoverText, ChatFormatting color) {
		return Component.literal(label).withStyle(style -> style
				.withColor(color)
				.withClickEvent(new ClickEvent.RunCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(
						Component.literal(hoverText).withStyle(ChatFormatting.GRAY)
								.append(Component.literal("\n" + command).withStyle(ChatFormatting.DARK_GRAY))
				)));
	}

	public static MutableComponent suggestButton(String label, String command, String hoverText, ChatFormatting color) {
		return Component.literal(label).withStyle(style -> style
				.withColor(color)
				.withClickEvent(new ClickEvent.SuggestCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(
						Component.literal(hoverText).withStyle(ChatFormatting.GRAY)
								.append(Component.literal("\n" + command).withStyle(ChatFormatting.DARK_GRAY))
				)));
	}

	/**
	 * Builds a Carpet-style multi-line interactive option card:
	 * <pre>
	 * title
	 * description
	 * Tags: [tag1], [tag2]
	 * Current value: on (modified)
	 * Options: [ on  off ]
	 * </pre>
	 */
	public static MutableComponent optionCard(
			String title,
			String description,
			List<String> tags,
			String currentValue,
			ChatFormatting valueColor,
			boolean isDefault,
			List<OptionChoice> options,
			Component extraLine
	) {
		MutableComponent card = Component.empty();
		// Line 1: Bold White title
		card.append(Component.literal(title).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
		// Line 2: Description
		card.append(Component.literal("\n"))
				.append(Component.literal(description).withStyle(ChatFormatting.GRAY));
		// Line 3: Tags
		if (tags != null && !tags.isEmpty()) {
			card.append(Component.literal("\n"))
					.append(Component.literal("Tags: ").withStyle(ChatFormatting.GRAY));
			for (int i = 0; i < tags.size(); i++) {
				if (i > 0) {
					card.append(Component.literal(", ").withStyle(ChatFormatting.GRAY));
				}
				card.append(Component.literal("[" + tags.get(i) + "]").withStyle(ChatFormatting.AQUA));
			}
		}
		// Line 4: Current value + (default) / (modified)
		card.append(Component.literal("\n"))
				.append(Component.literal("Current value: ").withStyle(ChatFormatting.GRAY))
				.append(Component.literal(currentValue).withStyle(valueColor, ChatFormatting.BOLD))
				.append(Component.literal(isDefault ? " (default)" : " (modified)")
						.withStyle(isDefault ? ChatFormatting.DARK_GRAY : ChatFormatting.GREEN));
		// Optional extra line (e.g. runtime state or numeric params)
		if (extraLine != null) {
			card.append(Component.literal("\n")).append(extraLine);
		}
		// Line 5: Clickable Options: [ opt1  opt2 ]
		if (options != null && !options.isEmpty()) {
			card.append(Component.literal("\n"))
					.append(Component.literal("Options: ").withStyle(ChatFormatting.GRAY))
					.append(Component.literal("[ ").withStyle(ChatFormatting.YELLOW));
			for (int i = 0; i < options.size(); i++) {
				if (i > 0) {
					card.append(Component.literal("  "));
				}
				OptionChoice opt = options.get(i);
				if (opt.active()) {
					card.append(Component.literal(opt.label()).withStyle(style -> style
							.withColor(ChatFormatting.YELLOW)
							.withUnderlined(true)
							.withHoverEvent(new HoverEvent.ShowText(
									Component.literal("当前已选: " + opt.label()).withStyle(ChatFormatting.YELLOW)))));
				} else {
					card.append(Component.literal(opt.label()).withStyle(style -> style
							.withColor(ChatFormatting.GREEN)
							.withClickEvent(new ClickEvent.RunCommand(opt.command()))
							.withHoverEvent(new HoverEvent.ShowText(
									Component.literal(opt.hoverText()).withStyle(ChatFormatting.GRAY)
											.append(Component.literal("\n" + opt.command()).withStyle(ChatFormatting.DARK_GRAY))))));
				}
			}
			card.append(Component.literal(" ]").withStyle(ChatFormatting.YELLOW));
		}
		return card;
	}
}
