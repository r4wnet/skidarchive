package de.sebtro.trails.gui;

import de.sebtro.trails.TrailsClient;
import de.sebtro.trails.config.EffectCategory;
import de.sebtro.trails.config.TrailsConfig;
import de.sebtro.trails.effect.EffectSelection;
import de.sebtro.trails.effect.KillEffects;
import de.sebtro.trails.effect.MaceEffects;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.text.StyleSpriteSource;
import net.minecraft.client.gui.Click;
import net.minecraft.util.math.Vec3d;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmLinkScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;

/**
 * The "Player Effects" settings screen: a custom-drawn rounded panel with three tabs
 * (Trail, Kill, Mace). All widgets are immediate-mode: every frame they are drawn and
 * register a {@link HitArea} that {@link #mouseClicked} tests against.
 */
public class PlayerEffectsScreen extends Screen {
	private static final Identifier UI = Identifier.of("sebtro_trails", "ui");
	private static final Identifier TITLE = Identifier.of("sebtro_trails", "title");
	private static final Identifier LOGO = Identifier.of("sebtro_trails", "textures/gui/logo.png");
	private static final int TEXT = 0xFFF2F2F5;
	private static final int TEXT_SOFT = 0xFF9A9AA6;
	private static final int TEXT_DIM = 0xFF60606C;
	private static final int SUB = 0xFF6F6F7B;
	private static final int LINE = 0x12FFFFFF;
	private static final int ACCENT = 0xFF8A6CFF;
	private static final int TRACK_OFF = 0xFF18181D;
	private static final int KNOB_OFF = 0xFF74747E;
	private static final int CARD = 0xFF040405;
	private static final int BUTTON = 0xFF0A0A0D;
	private static final int BUTTON_HOVER = 0xFF16161B;
	/** Panel corner radius. */
	private static final float R = 10.0F;
	private static final int HEADER = 30;
	private static final int TABS = 26;
	private static final int FOOTER = 28;
	private static final int PAD = 12;
	private static final int ROW = 25;
	private static final int PREVIEW = 36;
	private static final int MOST_ROWS = 5;
	/** Animated panel size; static so it survives reopening the screen. */
	private static float panelW = -1.0F;
	private static float panelH = -1.0F;
	private float gridScroll;
	private float gridX;
	private float gridY;
	private float gridW;
	private float gridH;
	private float gridContent;
	private static final String[] TAB_NAMES = new String[]{"Trail", "Kill", "Mace"};
	/** Selected tab: 0 = trail, 1.. = {@link EffectCategory#values()} index + 1. */
	private static int tab;
	private final Screen parent;
	private final long opened = System.currentTimeMillis();
	private long lastFrame = System.currentTimeMillis();
	/** Animated toggle knob positions: 0 = header toggle, 1 = self trail, 2 = player trail. */
	private final float[] knobs = new float[4];
	private final float[] rowHover = new float[MOST_ROWS];
	private float doneHover;
	private float resetHover;
	private boolean dragging;
	private float sliderX;
	private float sliderW;
	private final List<HitArea> hits = new ArrayList<>();

	public PlayerEffectsScreen(Screen parent) {
		super(Text.literal("Player Effects"));
		this.parent = parent;
		TrailsConfig config = TrailsConfig.get();
		this.knobs[0] = headerOn() ? 1.0F : 0.0F;
		this.knobs[1] = config.trailSelf ? 1.0F : 0.0F;
		this.knobs[2] = config.trailOthers ? 1.0F : 0.0F;
	}

	/** The effect category of the current tab, or {@code null} on the trail tab. */
	private static EffectCategory kind() {
		return tab == 0 ? null : EffectCategory.values()[tab - 1];
	}

	/** Whether the feature of the current tab is enabled (state of the header toggle). */
	private static boolean headerOn() {
		EffectCategory category = kind();
		return category == null ? TrailsConfig.get().trailEnabled() : category.settings().enabled;
	}

	private static void flipHeader() {
		EffectCategory category = kind();
		if (category == null) {
			TrailsConfig config = TrailsConfig.get();
			boolean wasEnabled = config.trailEnabled();
			// Turning trails on via the header only enables trails of other players; off disables both.
			config.trailSelf = false;
			config.trailOthers = !wasEnabled;
		} else {
			category.settings().enabled = !category.settings().enabled;
		}

		TrailsConfig.save();
	}

	private static Text ui(String text) {
		return Text.literal(text).styled(style -> style.withFont(new StyleSpriteSource.Font(UI)));
	}

	private static Text title(String text) {
		return Text.literal(text).styled(style -> style.withFont(new StyleSpriteSource.Font(TITLE)));
	}

	private void text(DrawContext context, Text text, float x, float y, int color) {
		context.drawText(this.textRenderer, text, Math.round(x), Math.round(y), color, false);
	}

	/** Draws UI-font text vertically centered on {@code centerY}. */
	private void mid(DrawContext context, Text text, float x, float centerY, int color) {
		this.text(context, text, x, centerY - 5.0F, color);
	}

	/** Draws title-font text vertically centered on {@code centerY}. */
	private void midTitle(DrawContext context, Text text, float x, float centerY, int color) {
		this.text(context, text, x, centerY - 3.0F, color);
	}

	private int width(Text text) {
		return this.textRenderer.getWidth(text);
	}

	@Override
	public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
		super.renderBackground(context, mouseX, mouseY, delta);
		context.fill(0, 0, this.width, this.height, 0x66000000);
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		super.render(context, mouseX, mouseY, delta);
		long now = System.currentTimeMillis();
		float dt = Math.min(0.1F, (float)(now - this.lastFrame) / 1000.0F);
		this.lastFrame = now;
		this.hits.clear();
		TrailsConfig config = TrailsConfig.get();
		boolean effectTab = tab >= 1; // NOTE: unused in the released build
		float targetW = Math.min(Math.max(280.0F, Math.min(350.0F, (float)this.width * 0.5F)), (float)(this.width - 16));
		float targetH = (float)Math.min(261, this.height - 16);
		panelW = panelW < 0.0F ? targetW : approach(panelW, targetW, dt * 1400.0F);
		panelH = panelH < 0.0F ? targetH : approach(panelH, targetH, dt * 900.0F);
		float w = panelW;
		float h = panelH;
		float intro = ease(Math.min(1.0F, (float)(now - this.opened) / 220.0F));
		float x = ((float)this.width - w) / 2.0F;
		float y = ((float)this.height - h) / 2.0F + (1.0F - intro) * 8.0F;
		RoundedShapes.shadow(context, x, y + 5.0F, w, h, R, 24.0F, 0.85F);
		RoundedShapes.panel(context, x, y, w, h, R, 0x6A3CFF);
		this.header(context, x, y, w, mouseX, mouseY, dt);
		this.tabs(context, x, y + HEADER, w, mouseX, mouseY);
		float contentX = x + PAD;
		float contentY = y + HEADER + TABS;
		float contentW = w - PAD * 2;
		if (kind() != null) {
			this.effectPage(context, x, y + HEADER + TABS, w, h - HEADER - TABS - FOOTER, mouseX, mouseY, dt, now);
			this.footer(context, x, y + h - FOOTER, w, mouseX, mouseY, dt);
			this.knobs[0] = approach(this.knobs[0], headerOn() ? 1.0F : 0.0F, dt * 9.0F);
		} else {
			float previewH = PREVIEW;
			RoundedShapes.fill(context, contentX, contentY, contentW, previewH, 8.0F, CARD);
			RoundedShapes.outline(context, contentX, contentY, contentW, previewH, 8.0F, 0x10FFFFFF);
			context.enableScissor(Math.round(contentX + 1.0F), Math.round(contentY + 1.0F), Math.round(contentX + contentW - 1.0F), Math.round(contentY + previewH - 1.0F));
			this.trailPreview(context, contentX, contentY, contentW, previewH, now, config);
			context.disableScissor();
			float rowY = contentY + previewH + 6.0F;
			float controlsRight = x + w - PAD - 4.0F;
			if (kind() == null) { // NOTE: always true here (redundant check kept from the release build)
				this.row(context, 0, x, rowY, w, "Self Trail", "Strands behind you", mouseX, mouseY, dt);
				this.toggle(context, controlsRight - 24.0F, rowY + ROW / 2.0F - 6.0F, 1, config.trailSelf, () -> {
					config.trailSelf = !config.trailSelf;
					TrailsConfig.save();
				});
				rowY += ROW;
				this.row(context, 1, x, rowY, w, "Player Trail", "Strands behind other players", mouseX, mouseY, dt);
				this.toggle(context, controlsRight - 24.0F, rowY + ROW / 2.0F - 6.0F, 2, config.trailOthers, () -> {
					config.trailOthers = !config.trailOthers;
					TrailsConfig.save();
				});
				rowY += ROW;
				this.row(context, 2, x, rowY, w, "Color", TrailsConfig.COLOR_NAMES[Math.floorMod(config.trailColor, TrailsConfig.COLORS.length)], mouseX, mouseY, dt);
				this.swatches(context, controlsRight, rowY + ROW / 2.0F, config.trailColor, mouseX, mouseY, index -> config.trailColor = index);
				rowY += ROW;
				this.row(context, 3, x, rowY, w, "Length", "How long the strands stay", mouseX, mouseY, dt);
				this.segments(context, controlsRight, rowY + ROW / 2.0F, TrailsConfig.TRAIL_LENGTH_NAMES, config.trailLength, mouseX, mouseY, index -> config.trailLength = index);
				rowY += ROW;
				this.row(context, 4, x, rowY, w, "Opacity", "How see-through the strands are", mouseX, mouseY, dt);
				this.slider(context, controlsRight, rowY + ROW / 2.0F, config.opacity(), mouseX, mouseY);
			}

			this.footer(context, x, y + h - FOOTER, w, mouseX, mouseY, dt);
			this.knobs[0] = approach(this.knobs[0], headerOn() ? 1.0F : 0.0F, dt * 9.0F);
			this.knobs[1] = approach(this.knobs[1], config.trailSelf ? 1.0F : 0.0F, dt * 9.0F);
			this.knobs[2] = approach(this.knobs[2], config.trailOthers ? 1.0F : 0.0F, dt * 9.0F);
		}
	}

	/** Header bar: logo + title, discord link, reset button and the tab's master toggle. */
	private void header(DrawContext context, float x, float y, float w, int mouseX, int mouseY, float dt) {
		float centerY = y + HEADER / 2.0F;
		float toggleX = x + w - PAD - 24.0F;
		this.toggle(context, toggleX, centerY - 6.0F, 0, headerOn(), PlayerEffectsScreen::flipHeader);
		Text resetLabel = ui("Reset");
		float resetW = (float)(this.width(resetLabel) + 16);
		float resetH = 16.0F;
		float resetX = toggleX - 8.0F - resetW;
		float resetY = centerY - resetH / 2.0F;
		boolean resetHovered = inside(mouseX, mouseY, resetX, resetY, resetW, resetH);
		this.resetHover = approach(this.resetHover, resetHovered ? 1.0F : 0.0F, dt * 10.0F);
		RoundedShapes.fill(context, resetX, resetY, resetW, resetH, 5.0F, mix(BUTTON, BUTTON_HOVER, this.resetHover));
		RoundedShapes.outline(context, resetX, resetY, resetW, resetH, 5.0F, resetHovered ? 0x26FFFFFF : 0x14FFFFFF);
		this.mid(context, resetLabel, resetX + 8.0F, centerY, mix(TEXT_SOFT, TEXT, this.resetHover));
		this.hits.add(new HitArea(resetX, resetY, resetW, resetH, TrailsConfig::reset));
		Text titleText = title("Player Effects");
		float titleW = (float)(19 + this.width(titleText));
		float titleX = x + (w - titleW) / 2.0F;
		context.drawTexture(RenderPipelines.GUI_TEXTURED, LOGO, Math.round(titleX), Math.round(centerY - 7.0F), 0.0F, 0.0F, 14, 14, 14, 14, 14, 14);
		this.midTitle(context, titleText, titleX + 19.0F, centerY, TEXT);
		Text link = ui("discord.gg/sebtro");
		float linkW = (float)this.width(link);
		float linkX = x + PAD;
		if (linkX + linkW + 8.0F < titleX) {
			boolean linkHovered = inside(mouseX, mouseY, linkX - 2.0F, centerY - 8.0F, linkW + 4.0F, 16.0F);
			this.mid(context, link, linkX, centerY, linkHovered ? 0xFFB9A6FF : TEXT_DIM);
			if (linkHovered) {
				context.fill(Math.round(linkX), Math.round(centerY + 6.0F), Math.round(linkX + linkW), Math.round(centerY + 6.0F) + 1, 0x80B9A6FF);
			}

			this.hits.add(new HitArea(linkX - 2.0F, centerY - 8.0F, linkW + 4.0F, 16.0F, () -> ConfirmLinkScreen.open(this, "https://discord.gg/sebtro", true)));
		}

		context.fill(Math.round(x + 1.0F), Math.round(y + HEADER), Math.round(x + w - 1.0F), Math.round(y + HEADER) + 1, LINE);
	}

	/** Segmented tab bar; each tab shows a dot that lights up when its feature is enabled. */
	private void tabs(DrawContext context, float x, float y, float w, int mouseX, int mouseY) {
		float barX = x + PAD;
		float barW = w - PAD * 2;
		float barH = 17.0F;
		float barY = y + (TABS - barH) / 2.0F;
		RoundedShapes.fill(context, barX, barY, barW, barH, 6.0F, 0xFF060608);
		RoundedShapes.outline(context, barX, barY, barW, barH, 6.0F, 0x10FFFFFF);
		float tabW = (barW - 4.0F) / (float)TAB_NAMES.length;

		for (int i = 0; i < TAB_NAMES.length; ++i) {
			final int index = i;
			float tabX = barX + 2.0F + (float)i * tabW;
			boolean selected = tab == i;
			boolean hovered = inside(mouseX, mouseY, tabX, barY + 2.0F, tabW, barH - 4.0F);
			if (selected) {
				RoundedShapes.fill(context, tabX, barY + 2.0F, tabW, barH - 4.0F, 4.0F, 0xFF1C1C23);
			}

			boolean enabled = i == 0 ? TrailsConfig.get().trailEnabled() : EffectCategory.values()[i - 1].settings().enabled;
			Text label = ui(TAB_NAMES[i]);
			float labelX = tabX + (tabW - (float)this.width(label) - 6.0F) / 2.0F;
			RoundedShapes.circle(context, labelX + 1.5F, barY + barH / 2.0F, 3.0F, enabled ? ACCENT : 0xFF2A2A31);
			this.mid(context, label, labelX + 6.0F, barY + barH / 2.0F, selected ? TEXT : (hovered ? TEXT_SOFT : TEXT_DIM));
			this.hits.add(new HitArea(tabX, barY + 2.0F, tabW, barH - 4.0F, () -> {
				tab = index;
				this.knobs[0] = headerOn() ? 1.0F : 0.0F;
			}));
		}
	}

	/** Footer: hint text and the "Done" button with an arrow. */
	private void footer(DrawContext context, float x, float y, float w, int mouseX, int mouseY, float dt) {
		context.fill(Math.round(x + 1.0F), Math.round(y), Math.round(x + w - 1.0F), Math.round(y) + 1, LINE);
		float centerY = y + FOOTER / 2.0F;
		this.mid(context, ui("Only you see trails and effects"), x + PAD, centerY, TEXT_DIM);
		Text doneLabel = ui("Done");
		float arrowLen = 7.0F;
		float buttonW = (float)(this.width(doneLabel) + 5) + arrowLen + 18.0F;
		float buttonH = 18.0F;
		float buttonX = x + w - PAD - buttonW;
		float buttonY = centerY - buttonH / 2.0F;
		boolean hovered = inside(mouseX, mouseY, buttonX, buttonY, buttonW, buttonH);
		this.doneHover = approach(this.doneHover, hovered ? 1.0F : 0.0F, dt * 10.0F);
		RoundedShapes.fill(context, buttonX, buttonY, buttonW, buttonH, 5.0F, mix(BUTTON, BUTTON_HOVER, this.doneHover));
		RoundedShapes.outline(context, buttonX, buttonY, buttonW, buttonH, 5.0F, 0x14FFFFFF);
		int color = mix(TEXT_SOFT, TEXT, this.doneHover);
		this.mid(context, doneLabel, buttonX + 9.0F, centerY, color);
		arrow(context, buttonX + 9.0F + (float)this.width(doneLabel) + 5.0F + this.doneHover, centerY, arrowLen, color);
		this.hits.add(new HitArea(buttonX, buttonY, buttonW, buttonH, this::close));
	}

	/** Right-pointing arrow drawn from small dots. */
	private static void arrow(DrawContext context, float x, float centerY, float length, int color) {
		float dotSize = 1.3F;

		for (float d = 0.0F; d <= length; d += 0.35F) {
			RoundedShapes.circle(context, x + d, centerY, dotSize, color);
		}

		for (float d = 0.0F; d <= 2.6F; d += 0.35F) {
			RoundedShapes.circle(context, x + length - d, centerY - d, dotSize, color);
			RoundedShapes.circle(context, x + length - d, centerY + d, dotSize, color);
		}
	}

	/** Settings row with title, subtitle and an animated hover highlight. */
	private void row(DrawContext context, int index, float x, float y, float w, String title, String subtitle, int mouseX, int mouseY, float dt) {
		float hoverX = x + PAD - 5.0F;
		float hoverW = w - 14.0F;
		boolean hovered = inside(mouseX, mouseY, hoverX, y + 1.0F, hoverW, 23.0F);
		this.rowHover[index] = approach(this.rowHover[index], hovered ? 1.0F : 0.0F, dt * 10.0F);
		if (this.rowHover[index] > 0.01F) {
			RoundedShapes.fill(context, hoverX, y + 1.0F, hoverW, 23.0F, 7.0F, withAlpha(0xFFFFFF, Math.round(7.0F * this.rowHover[index])));
		}

		float centerY = y + ROW / 2.0F;
		this.mid(context, ui(title), x + PAD, centerY - 5.0F, TEXT);
		this.mid(context, ui(subtitle), x + PAD, centerY + 5.0F, SUB);
	}

	/**
	 * Animated on/off switch. The knob position comes from {@code knobs[knobIndex]}.
	 * NOTE: {@code on} is unused; the state is animated in {@link #render} instead.
	 */
	private void toggle(DrawContext context, float x, float y, int knobIndex, boolean on, Runnable action) {
		float trackW = 24.0F;
		float trackH = 12.0F;
		float knob = this.knobs[knobIndex];
		RoundedShapes.fill(context, x, y, trackW, trackH, trackH / 2.0F, mix(TRACK_OFF, ACCENT, knob));
		float knobSize = trackH - 4.0F;
		float knobX = x + 2.0F + (trackW - 4.0F - knobSize) * ease(knob);
		RoundedShapes.circle(context, knobX + knobSize / 2.0F, y + trackH / 2.0F, knobSize, mix(KNOB_OFF, 0xFFFFFFFF, knob));
		this.hits.add(new HitArea(x - 3.0F, y - 3.0F, trackW + 6.0F, trackH + 6.0F, action));
	}

	/** Row of color swatches, right-aligned to {@code right}. */
	private void swatches(DrawContext context, float right, float centerY, int selectedIndex, int mouseX, int mouseY, IntConsumer onSelect) {
		int count = TrailsConfig.COLORS.length;
		float size = 8.0F;
		float gap = 6.0F;
		float startX = right - (float)count * size - (float)(count - 1) * gap;

		for (int i = 0; i < count; ++i) {
			final int index = i;
			float swatchX = startX + (float)i * (size + gap);
			boolean selected = Math.floorMod(selectedIndex, count) == i;
			boolean hovered = inside(mouseX, mouseY, swatchX - 3.0F, centerY - size / 2.0F - 3.0F, size + 6.0F, size + 6.0F);
			if (selected || hovered) {
				RoundedShapes.circle(context, swatchX + size / 2.0F, centerY, size + 5.0F, selected ? 0xD0FFFFFF : 0x40FFFFFF);
				RoundedShapes.circle(context, swatchX + size / 2.0F, centerY, size + 3.0F, 0xFF000000);
			}

			RoundedShapes.circle(context, swatchX + size / 2.0F, centerY, size, 0xFF000000 | TrailsConfig.COLORS[i]);
			this.hits.add(new HitArea(swatchX - 3.0F, centerY - size / 2.0F - 3.0F, size + 6.0F, size + 6.0F, () -> {
				onSelect.accept(index);
				TrailsConfig.save();
			}));
		}
	}

	/** Segmented selector (e.g. trail length), right-aligned to {@code right}. */
	private void segments(DrawContext context, float right, float centerY, String[] labels, int selectedIndex, int mouseX, int mouseY, IntConsumer onSelect) {
		float[] segmentW = new float[labels.length];
		float totalW = 4.0F;

		for (int i = 0; i < labels.length; ++i) {
			segmentW[i] = (float)(this.width(ui(labels[i])) + 12);
			totalW += segmentW[i];
		}

		float barH = 16.0F;
		float barX = right - totalW;
		float barY = centerY - barH / 2.0F;
		RoundedShapes.fill(context, barX, barY, totalW, barH, 6.0F, 0xFF060608);
		RoundedShapes.outline(context, barX, barY, totalW, barH, 6.0F, 0x10FFFFFF);
		float segmentX = barX + 2.0F;

		for (int i = 0; i < labels.length; ++i) {
			final int index = i;
			boolean selected = Math.floorMod(selectedIndex, labels.length) == i;
			boolean hovered = inside(mouseX, mouseY, segmentX, barY + 2.0F, segmentW[i], barH - 4.0F);
			if (selected) {
				RoundedShapes.fill(context, segmentX, barY + 2.0F, segmentW[i], barH - 4.0F, 4.0F, 0xFF1C1C23);
			}

			Text label = ui(labels[i]);
			this.mid(context, label, segmentX + (segmentW[i] - (float)this.width(label)) / 2.0F, centerY, selected ? TEXT : (hovered ? TEXT_SOFT : TEXT_DIM));
			this.hits.add(new HitArea(segmentX, barY + 2.0F, segmentW[i], barH - 4.0F, () -> {
				onSelect.accept(index);
				TrailsConfig.save();
			}));
			segmentX += segmentW[i];
		}
	}

	/** Opacity slider (10% - 100%) with a percentage label, right-aligned to {@code right}. */
	private void slider(DrawContext context, float right, float centerY, float value, int mouseX, int mouseY) {
		Text valueLabel = ui(Math.round(value * 100.0F) + "%");
		float labelW = (float)this.width(ui("100%"));
		this.mid(context, valueLabel, right - (float)this.width(valueLabel), centerY, TEXT_SOFT);
		float trackW = 96.0F;
		float trackX = right - labelW - 8.0F - trackW;
		this.sliderX = trackX;
		this.sliderW = trackW;
		RoundedShapes.fill(context, trackX, centerY - 1.5F, trackW, 3.0F, 1.5F, TRACK_OFF);
		float fraction = (value - 0.1F) / 0.9F;
		RoundedShapes.fill(context, trackX, centerY - 1.5F, Math.max(3.0F, trackW * fraction), 3.0F, 1.5F, ACCENT);
		boolean active = this.dragging || inside(mouseX, mouseY, trackX - 4.0F, centerY - 7.0F, trackW + 8.0F, 14.0F);
		RoundedShapes.circle(context, trackX + trackW * fraction, centerY, active ? 10.0F : 9.0F, 0xFFFFFFFF);
		this.hits.add(new HitArea(trackX - 4.0F, centerY - 7.0F, trackW + 8.0F, 14.0F, () -> this.dragging = true));
	}

	private void setOpacity(double mouseX) {
		float fraction = (float)Math.max(0.0, Math.min(1.0, (mouseX - (double)this.sliderX) / (double)this.sliderW));
		TrailsConfig.get().trailOpacity = 0.1F + 0.9F * fraction;
	}

	/** Animated preview of the trail: three wavy strands flowing left from a glowing head. */
	private void trailPreview(DrawContext context, float x, float y, float w, float h, long now, TrailsConfig config) {
		int rgb = config.trailColorRgb();
		boolean enabled = config.trailEnabled();
		float time = (float)(now % 100000L) / 1000.0F;
		float headX = x + w * 0.82F;
		float centerY = y + h / 2.0F;
		float length = w * 0.78F * ((float)config.trailLengthMs() / 2800.0F);
		float alpha = config.opacity() * (enabled ? 1.0F : 0.25F);
		int argb = 0xFF000000 | rgb;
		List<float[]> points = new ArrayList<>();

		for (int strand = 0; strand < 3; ++strand) {
			for (float dist = 0.0F; dist < length; ++dist) {
				float t = dist / length;
				float px = headX - dist;
				float amplitude = 2.0F + 10.0F * (float)Math.pow(t, 0.8);
				float wave = (float)Math.sin(dist * 0.09F - time * 3.2F + (float)strand * 2.094F);
				float wobble = 0.8F + 0.35F * (float)Math.sin(dist * 0.03F + (float)strand * 2.1F);
				float py = centerY + wave * amplitude * wobble + (float)Math.sin(dist * 0.02F - time) * 2.0F * t;
				float fade = (float)Math.pow(1.0F - t, 1.6) * Math.min(1.0F, dist / 10.0F) * alpha;
				if (fade >= 0.02F) {
					points.add(new float[]{px, py, fade});
				}
			}
		}

		for (float[] point : points) {
			RoundedShapes.circle(context, point[0], point[1], 3.2F, withAlpha(argb, Math.round(26.0F * point[2])));
		}

		for (float[] point : points) {
			RoundedShapes.circle(context, point[0], point[1], 1.5F, withAlpha(argb, Math.round(230.0F * point[2])));
		}

		RoundedShapes.circle(context, headX + 3.0F, centerY, 6.0F, withAlpha(0xFFFFFF, enabled ? 40 : 15));
		RoundedShapes.circle(context, headX + 3.0F, centerY, 3.0F, withAlpha(0xFFFFFF, enabled ? 210 : 70));
	}

	/** Kill / Mace tab: scrollable grid of effect styles, color picker and "Test in game" button. */
	private void effectPage(DrawContext context, float x, float y, float w, float h, int mouseX, int mouseY, float dt, long now) {
		EffectCategory category = kind();
		TrailsConfig.EffectSettings settings = category.settings();
		String[][] effects = category == EffectCategory.KILL ? KillEffects.EFFECTS : MaceEffects.EFFECTS;
		List<String> names = new ArrayList<>();
		List<String> ids = new ArrayList<>();
		names.add("None");
		ids.add("");

		for (String[] effect : effects) {
			ids.add(effect[0]);
			names.add(effect[1]);
		}

		int effectCount = names.size() - 1;
		int selected = settings.enabled ? 1 + Math.floorMod(settings.effect, effectCount) : 0;
		float left = x + PAD;
		float gridWidth = (w - PAD * 2) * 0.5F;
		float sideX = left + gridWidth + 10.0F;
		float sideW = x + w - PAD - sideX;
		float headingY = y + 4.0F;
		Text heading = ui(category.displayName + " effects");
		this.mid(context, heading, left, headingY + 8.0F, TEXT);
		float top = headingY + 22.0F;
		float gridHeight = y + h - top - 16.0F;
		int columns = 5;
		float gap = 4.0F;
		float cell = (gridWidth - gap * (float)(columns - 1)) / (float)columns;
		float pitch = cell + gap;
		String caption = names.get(selected);
		List<Integer> order = new ArrayList<>();

		for (int i = 0; i < names.size(); ++i) {
			order.add(i);
		}

		float contentHeight = (float)((order.size() + columns - 1) / columns) * pitch;
		this.gridX = left;
		this.gridY = top;
		this.gridW = gridWidth;
		this.gridH = gridHeight;
		this.gridContent = contentHeight;
		this.gridScroll = Math.max(0.0F, Math.min(this.gridScroll, Math.max(0.0F, contentHeight - gridHeight)));
		context.enableScissor(Math.round(left - 2.0F), Math.round(top), Math.round(left + gridWidth + 2.0F), Math.round(top + gridHeight));

		for (int slot = 0; slot < order.size(); ++slot) {
			int entry = order.get(slot);
			float cellX = left + (float)(slot % columns) * (cell + gap);
			float cellY = top + (float)(slot / columns) * pitch - this.gridScroll;
			if (!(cellY + pitch < top) && !(cellY > top + gridHeight)) {
				boolean isSelected = entry == selected;
				boolean mouseInGrid = (float)mouseY >= top && (float)mouseY <= top + gridHeight;
				boolean hovered = mouseInGrid && inside(mouseX, mouseY, cellX, cellY, cell, cell);
				if (hovered) {
					caption = names.get(entry);
				}

				RoundedShapes.fill(context, cellX, cellY, cell, cell, 5.0F, isSelected ? 0xFF14122B : (hovered ? 0xFF111115 : BUTTON));
				RoundedShapes.outline(context, cellX, cellY, cell, cell, 5.0F, isSelected ? ACCENT : (hovered ? 0x30FFFFFF : 0x16FFFFFF));
				float iconX = cellX + cell / 2.0F;
				float iconY = cellY + cell / 2.0F;
				context.enableScissor(Math.round(cellX + 1.0F), Math.round(Math.max(cellY + 1.0F, top)), Math.round(cellX + cell - 1.0F), Math.round(Math.min(cellY + cell - 1.0F, top + gridHeight)));
				if (entry == 0) {
					RoundedShapes.circle(context, iconX, iconY, 3.0F, 0xFF2A2A31);
				} else {
					this.icon(context, ids.get(entry), iconX, iconY + cell * 0.07F, cell * 0.64F, now, settings.colorRgb());
				}

				context.disableScissor();
				if (mouseInGrid) {
					this.hits.add(new HitArea(cellX, cellY, cell, cell, () -> {
						if (entry == 0) {
							settings.enabled = false;
						} else {
							settings.effect = entry - 1;
							settings.enabled = true;
						}

						TrailsConfig.save();
					}));
				}
			}
		}

		context.disableScissor();
		this.mid(context, ui(caption), left, top + gridHeight + 8.0F, TEXT_SOFT);
		float rowY = y + 4.0F;
		float swatchRight = sideX + sideW - 4.0F;
		this.row(context, 0, sideX - PAD, rowY, sideW + PAD * 2, "Color", TrailsConfig.COLOR_NAMES[Math.floorMod(settings.color, TrailsConfig.COLORS.length)], mouseX, mouseY, dt);
		this.swatches(context, swatchRight, rowY + ROW / 2.0F, settings.color, mouseX, mouseY, index -> settings.color = index);
		rowY += ROW;
		rowY += 15.0F;
		Text testLabel = ui(settings.enabled ? "Test in game" : "Pick a style first");
		float buttonW = (float)(this.width(testLabel) + 20);
		float buttonH = 17.0F;
		float buttonX = sideX + (sideW - buttonW) / 2.0F;
		boolean buttonHovered = settings.enabled && inside(mouseX, mouseY, buttonX, rowY + 2.0F, buttonW, buttonH);
		RoundedShapes.fill(context, buttonX, rowY + 2.0F, buttonW, buttonH, 5.0F, buttonHovered ? BUTTON_HOVER : BUTTON);
		RoundedShapes.outline(context, buttonX, rowY + 2.0F, buttonW, buttonH, 5.0F, buttonHovered ? 0x30FFFFFF : 0x14FFFFFF);
		this.mid(context, testLabel, buttonX + 10.0F, rowY + 2.0F + buttonH / 2.0F, settings.enabled ? (buttonHovered ? TEXT : TEXT_SOFT) : TEXT_DIM);
		if (settings.enabled && this.client != null && this.client.player != null) {
			this.hits.add(new HitArea(buttonX, rowY + 2.0F, buttonW, buttonH, () -> this.testScene(category)));
		}
	}

	/**
	 * Closes the screen and plays the selected effect 4 blocks in front of the player;
	 * {@link TrailsClient#reopenAt} reopens the menu 3 seconds later.
	 */
	private void testScene(EffectCategory category) {
		ClientPlayerEntity player = this.client.player;
		Vec3d forward = player.getRotationVector().multiply(1.0, 0.0, 1.0).normalize().multiply(4.0);
		Vec3d pos = new Vec3d(player.getX() + forward.x, player.getY(), player.getZ() + forward.z);
		TrailsConfig.save();
		this.client.setScreen(null);
		if (category == EffectCategory.KILL) {
			KillEffects.spawn(EffectSelection.killEffectId(), pos, "Test Dummy", 1);
		} else {
			MaceEffects.spawn(EffectSelection.maceEffectId(), pos, 10.0, 1.8F);
		}

		TrailsClient.reopenAt = System.currentTimeMillis() + 3000L;
	}

	/** Soft dot with alpha {@code alpha} (0..1); skipped when nearly invisible. */
	private static void dot(DrawContext context, float x, float y, float size, float alpha, int color) {
		if (alpha > 0.02F) {
			RoundedShapes.circle(context, x, y, size, withAlpha(color, Math.round(255.0F * Math.min(1.0F, alpha))));
		}
	}

	/** Ellipse of {@code count} dots; {@code yScale} squashes it vertically. */
	private static void ring(DrawContext context, float cx, float cy, float radius, float yScale, int count, float alpha, int color) {
		for (int i = 0; i < count; ++i) {
			double angle = Math.PI * 2.0 * (double)i / (double)count;
			dot(context, cx + (float)Math.cos(angle) * radius, cy + (float)Math.sin(angle) * radius * yScale, 1.8F, alpha, color);
		}
	}

	/** Icon animation: zig-zag lightning bolt with an impact flash. */
	private static void bolt(DrawContext context, float cx, float cy, float size, float t, int color) {
		float alpha = Math.max(0.0F, 1.0F - t * 1.5F);
		float[] offsets = new float[]{0.05F, -0.12F, 0.1F, -0.09F, 0.06F, 0.0F};

		for (int i = 0; i < offsets.length; ++i) {
			float segY = cy - size * 0.42F + (float)i * size * 0.14F;
			dot(context, cx + offsets[i] * size, segY, 2.2F, alpha, color);
			dot(context, cx + offsets[i] * size * 0.5F, segY + size * 0.07F, 1.6F, alpha, color);
		}

		dot(context, cx, cy + size * 0.34F, 4.0F * (1.0F - t), alpha, color);
	}

	/** Icon animation: falling meteor with a trail and an impact ring. */
	private static void streak(DrawContext context, float cx, float cy, float size, float t, int color) {
		float headX = cx - size * 0.38F + Math.min(1.0F, t * 1.4F) * size * 0.5F;
		float headY = cy - size * 0.4F + Math.min(1.0F, t * 1.4F) * size * 0.6F;

		for (int i = 0; i < 6; ++i) {
			dot(context, headX - (float)i * size * 0.06F, headY - (float)i * size * 0.08F, 3.0F - (float)i * 0.4F, 1.0F - (float)i / 6.0F, color);
		}

		if (t > 0.7F) {
			ring(context, cx + size * 0.12F, cy + size * 0.2F, (t - 0.7F) * size * 1.1F, 0.5F, 12, 1.0F - (t - 0.7F) / 0.3F, color);
		}
	}

	/** Draws the small looping animation that represents effect {@code effectId} in the grid. */
	private void icon(DrawContext context, String effectId, float cx, float cy, float size, long now, int rgb) {
		float t = (float)(now % 3000L) / 3000.0F;
		int base = 0xFF000000 | rgb;
		int light = 0xFF000000 | mix(rgb, 0xFFFFFF, 0.6F);
		switch (effectId) {
			case "lightning" -> bolt(context, cx, cy, size, t, light);
			case "shockwave", "ring" -> {
				ring(context, cx, cy + size * 0.1F, (0.08F + 0.4F * t) * size, 0.45F, 16, 1.0F - t, base);
				dot(context, cx, cy + size * 0.1F, 3.0F * (1.0F - t), 1.0F - t, light);
			}
			case "pillar" -> {
				float fade = t < 0.7F ? 1.0F : (1.0F - t) / 0.3F;

				for (int i = 0; i < 8; ++i) {
					dot(context, cx, cy + size * 0.4F - (float)i * size * 0.11F, 3.4F, fade * (0.5F + 0.5F * (float)i / 8.0F), i > 5 ? light : base);
				}
			}
			case "popup" -> {
				float popupY = cy + size * 0.2F - t * size * 0.4F;
				RoundedShapes.fill(context, cx - size * 0.22F, popupY - 2.0F, size * 0.44F, 4.0F, 2.0F, withAlpha(base, Math.round(230.0F * (1.0F - t * t))));
			}
			case "soul" -> {
				for (int i = 0; i < 3; ++i) {
					dot(context, cx + (float)Math.sin(t * 6.0F + (float)(i * 2)) * size * 0.12F, cy + size * 0.35F - t * size * 0.7F - (float)i * size * 0.09F, 3.0F - (float)i * 0.6F, 1.0F - t, i == 0 ? light : base);
				}
			}
			case "ufo" -> {
				RoundedShapes.fill(context, cx - size * 0.28F, cy - size * 0.34F, size * 0.56F, size * 0.1F, 3.0F, withAlpha(base, 230));
				float beamAlpha = 0.4F + 0.3F * (float)Math.sin(t * 18.0F);

				for (int i = 0; i < 5; ++i) {
					dot(context, cx, cy - size * 0.2F + (float)i * size * 0.13F, 2.0F + (float)i * 0.9F, beamAlpha, light);
				}
			}
			case "blackhole" -> {
				for (int i = 0; i < 12; ++i) {
					double angle = (double)i * 0.9 + (double)(t * 8.0F);
					float radius = size * 0.38F * (1.0F - (float)i / 13.0F) * (1.0F - t * 0.4F);
					dot(context, cx + (float)Math.cos(angle) * radius, cy + (float)Math.sin(angle) * radius, 2.0F, 0.9F, base);
				}

				dot(context, cx, cy, 4.0F, 1.0F, 0xFF000000);
			}
			case "meteor" -> streak(context, cx, cy, size, t, light);
			case "grave" -> {
				float stoneH = size * 0.4F * Math.min(1.0F, t * 3.0F);
				RoundedShapes.fill(context, cx - size * 0.14F, cy + size * 0.3F - stoneH, size * 0.28F, stoneH, 3.0F, withAlpha(base, 210));
			}
			case "snap" -> {
				for (int i = 0; i < 14; ++i) {
					float dist = t * size * 0.42F * (0.5F + (float)(i % 3) * 0.25F);
					dot(context, cx + (float)Math.cos((double)i * 0.45) * dist, cy - (float)Math.abs(Math.sin((double)i * 0.45)) * dist * 0.8F, 1.8F, 1.0F - t, i % 2 == 0 ? light : base);
				}
			}
			case "rocket" -> {
				float rocketY = cy + size * 0.4F - t * size * 0.8F;
				dot(context, cx, rocketY, 4.0F, 1.0F, light);

				for (int i = 1; i < 5; ++i) {
					dot(context, cx, rocketY + (float)i * size * 0.07F, 3.0F - (float)i * 0.5F, 0.9F - (float)i * 0.18F, base);
				}
			}
			case "anvil" -> {
				float anvilY = cy - size * 0.4F + Math.min(1.0F, t * 2.0F) * size * 0.62F;
				RoundedShapes.fill(context, cx - size * 0.16F, anvilY - size * 0.08F, size * 0.32F, size * 0.16F, 2.0F, withAlpha(base, 230));
				if (t > 0.5F) {
					ring(context, cx, cy + size * 0.3F, (t - 0.5F) * size * 0.7F, 0.4F, 12, 1.0F - (t - 0.5F) * 2.0F, light);
				}
			}
			case "tornado" -> {
				for (int i = 0; i < 10; ++i) {
					float radius = size * (0.06F + (float)i * 0.025F);
					dot(context, cx + (float)Math.cos(t * 12.0F + (float)i) * radius, cy + size * 0.38F - (float)i * size * 0.085F, 2.4F, 0.9F, base);
				}
			}
			case "freeze" -> {
				float pulse = 0.6F + 0.4F * (float)Math.sin(t * 12.0F);

				for (int arm = 0; arm < 6; ++arm) {
					for (int step = 1; step < 4; ++step) {
						dot(context, cx + (float)Math.cos((double)arm * Math.PI / 3.0) * (float)step * size * 0.12F, cy + (float)Math.sin((double)arm * Math.PI / 3.0) * (float)step * size * 0.12F, 2.2F, pulse, step == 3 ? light : base);
					}
				}
			}
			case "crater" -> {
				ring(context, cx, cy, Math.min(1.0F, t * 2.0F) * size * 0.36F, 0.5F, 14, 1.0F - t * 0.6F, base);

				for (int ray = 0; ray < 8; ++ray) {
					for (int step = 1; step < 4; ++step) {
						float dist = Math.min(1.0F, t * 2.0F) * (float)step * size * 0.11F;
						dot(context, cx + (float)Math.cos((double)ray * Math.PI / 4.0) * dist, cy + (float)Math.sin((double)ray * Math.PI / 4.0) * dist * 0.5F, 1.5F, 0.9F - t * 0.5F, light);
					}
				}
			}
			case "anime" -> {
				for (int ray = 0; ray < 8; ++ray) {
					for (int step = 0; step < 3; ++step) {
						float dist = (0.12F + (float)step * 0.1F + t * 0.3F) * size;
						dot(context, cx + (float)Math.cos((double)ray * Math.PI / 4.0) * dist, cy + (float)Math.sin((double)ray * Math.PI / 4.0) * dist, 2.0F - (float)step * 0.4F, 1.0F - t, light);
					}
				}
			}
			case "shatter" -> {
				for (int i = 0; i < 8; ++i) {
					float dist = t * size * 0.4F;
					float shardX = cx + (float)Math.cos((double)i * 0.8) * dist;
					float shardY = cy + (float)Math.sin((double)i * 0.8) * dist + t * t * size * 0.25F;
					RoundedShapes.fill(context, shardX - 1.5F, shardY - 1.5F, 3.0F, 3.0F, 1.0F, withAlpha(i % 2 == 0 ? light : base, Math.round(255.0F * (1.0F - t))));
				}
			}
			case "gravity" -> {
				ring(context, cx, cy, (0.4F - 0.3F * t) * size, 0.6F, 14, 1.0F - t * 0.5F, base);
				ring(context, cx, cy, (0.15F + 0.25F * t) * size, 0.6F, 10, 1.0F - t, light);
			}
			case "damage" -> {
				Text number = ui("37");
				this.mid(context, number, cx - (float)this.width(number) / 2.0F, cy + size * 0.2F - t * size * 0.4F, withAlpha(light, Math.round(255.0F * (1.0F - t * t))));
			}
			default -> {
				RoundedShapes.circle(context, cx, cy, size * 0.22F, withAlpha(base, 26));
				RoundedShapes.circle(context, cx, cy, size * 0.09F, withAlpha(base, 210));
			}
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
		if (tab >= 1 && inside(mouseX, mouseY, this.gridX, this.gridY, this.gridW, this.gridH)) {
			this.gridScroll = Math.max(0.0F, Math.min(this.gridScroll - (float)verticalAmount * 28.0F, Math.max(0.0F, this.gridContent - this.gridH)));
			return true;
		} else {
			return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
		}
	}

	@Override
	public boolean mouseClicked(Click click, boolean doubled) {
		if (click.button() == 0) {
			// Topmost (last registered) hit area wins.
			for (int i = this.hits.size() - 1; i >= 0; --i) {
				HitArea hit = this.hits.get(i);
				if (hit.contains(click.x(), click.y())) {
					hit.action().run();
					if (this.dragging) {
						this.setOpacity(click.x());
					}

					return true;
				}
			}
		}

		return super.mouseClicked(click, doubled);
	}

	@Override
	public boolean mouseDragged(Click click, double offsetX, double offsetY) {
		if (this.dragging) {
			this.setOpacity(click.x());
			return true;
		} else {
			return super.mouseDragged(click, offsetX, offsetY);
		}
	}

	@Override
	public boolean mouseReleased(Click click) {
		if (this.dragging) {
			this.dragging = false;
			TrailsConfig.save();
			return true;
		} else {
			return super.mouseReleased(click);
		}
	}

	@Override
	public void close() {
		TrailsConfig.save();
		this.client.setScreen(this.parent);
	}

	@Override
	public void removed() {
		RoundedShapes.clearCache();
		super.removed();
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	private static boolean inside(double px, double py, float x, float y, float w, float h) {
		return px >= (double)x && px < (double)(x + w) && py >= (double)y && py < (double)(y + h);
	}

	/** Moves {@code current} towards {@code target} by at most {@code step}. */
	private static float approach(float current, float target, float step) {
		return current < target ? Math.min(target, current + step) : Math.max(target, current - step);
	}

	/** Cubic ease-out. */
	private static float ease(float t) {
		return 1.0F - (1.0F - t) * (1.0F - t) * (1.0F - t);
	}

	private static int withAlpha(int rgb, int alpha) {
		return Math.max(0, Math.min(255, alpha)) << 24 | rgb & 0xFFFFFF;
	}

	/** Linear per-channel ARGB interpolation from {@code from} to {@code to}. */
	private static int mix(int from, int to, float t) {
		t = Math.max(0.0F, Math.min(1.0F, t));
		int a1 = from >>> 24;
		int r1 = from >> 16 & 255;
		int g1 = from >> 8 & 255;
		int b1 = from & 255;
		int a2 = to >>> 24;
		int r2 = to >> 16 & 255;
		int g2 = to >> 8 & 255;
		int b2 = to & 255;
		return Math.round((float)a1 + (float)(a2 - a1) * t) << 24 | Math.round((float)r1 + (float)(r2 - r1) * t) << 16 | Math.round((float)g1 + (float)(g2 - g1) * t) << 8 | Math.round((float)b1 + (float)(b2 - b1) * t);
	}

	/** Selects the tab shown the next time the screen is opened (0 = trail, 1 = kill, 2 = mace). */
	public static void showTab(int index) {
		tab = index;
	}

	/** Clickable rectangle registered while rendering. */
	record HitArea(float x, float y, float width, float height, Runnable action) {
		boolean contains(double px, double py) {
			return px >= (double)this.x && px < (double)(this.x + this.width) && py >= (double)this.y && py < (double)(this.y + this.height);
		}
	}
}
