package org.siddur.smart;

import com.codename1.components.SpanLabel;
import com.codename1.io.Storage;
import com.codename1.io.JSONParser;
import com.codename1.location.Location;
import com.codename1.location.LocationManager;
import com.codename1.ui.util.UITimer;
import com.codename1.system.Lifecycle;
import com.codename1.ui.Button;
import com.codename1.ui.Display;
import com.codename1.ui.Container;
import com.codename1.ui.Font;
import com.codename1.ui.Form;
import com.codename1.ui.Component;
import com.codename1.ui.Label;
import com.codename1.ui.layouts.BorderLayout;
import com.codename1.ui.layouts.BoxLayout;
import com.codename1.ui.layouts.FlowLayout;
import com.codename1.ui.plaf.Style;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shows the prayer content that applies on the current Hebrew day (see {@link DayConditions}
 * for which tags are recognised and {@link HalachicDay} for the sunset day boundary).
 */
public class SiddurChatGPT extends Lifecycle {
    private static final String FONT_KEY = "siddur.fontSize";
    private static final int MIN_FONT = 18;
    /** The maximum size never drops below this, even on a narrow screen. */
    private static final int MIN_FONT_CAP = 48;
    /** Starting size before the user has pinched. */
    private static final int DEFAULT_FONT = 40;
    private static final String LOCATION_KEY = "siddur.lastLocation";
    /** Used until the device reports a location. */
    private static final String DEFAULT_LOCATION_NAME = "Brooklyn, NY";
    private static final double DEFAULT_LATITUDE = 40.61;
    private static final double DEFAULT_LONGITUDE = -73.96;

    private int fontSize;
    /** Colour of words changed by a substitution. */
    private static final int SUBSTITUTED_COLOR = 0xcc0000;
    /** Pumpkin orange, behind the title bar. */
    private static final int TITLE_BAR_COLOR = 0xff7518;
    /**
     * Behind the prayer text. It must be painted opaque: with a see-through page, each repaint draws
     * over the last frame without clearing it, so after the text shrinks the old, larger rendering
     * stays visible behind the new one. White, to match the theme's dark text and white labels.
     */
    private static final int PAGE_COLOR = 0xffffff;
    private Map<String, Object> contentRoot;
    /** The prayer text: one child per line or instruction dropdown. */
    private Container content;
    /** Scrolls {@link #content}; text is resized only where this is showing (see {@link #resizeVisible}). */
    private Scroller scroller;
    private HalachicDay currentDay;
    private Simulator simulator;
    /** User switched on the bad-dream prayer for today; cleared when the Hebrew date changes. */
    private boolean badDream;
    private volatile double latitude = DEFAULT_LATITUDE;
    private volatile double longitude = DEFAULT_LONGITUDE;
    private volatile String locationSource = "default — " + DEFAULT_LOCATION_NAME;

    @Override
    public void runApp() {
        Object storedSize = Storage.getInstance().readObject(FONT_KEY);
        fontSize = storedSize instanceof Integer ? (Integer) storedSize : DEFAULT_FONT;

        Form form = new PinchZoomForm("Magen Abraham Siddur");
        paintTitleBar(form);
        fillBackground(form, PAGE_COLOR);
        fillBackground(form.getContentPane(), PAGE_COLOR);

        content = new Container(BoxLayout.y());
        // The text scrolls in its own container rather than the form's content pane, because
        // resizeVisible() needs to set the scroll position, which Codename One only allows from
        // inside the scrolling component.
        scroller = new Scroller();
        scroller.add(content);
        scroller.addScrollListener((x, y, oldX, oldY) -> resizeVisible());
        form.add(BorderLayout.CENTER, scroller);

        contentRoot = loadContent();
        simulator = new Simulator();
        form.getToolbar().addCommandToOverflowMenu("Simulator", null,
                evt -> simulator.show(form, () -> applyDay(true)));
        form.getToolbar().addCommandToOverflowMenu("Bad-dream prayer: show / hide", null, evt -> {
            badDream = !badDream;
            applyDay(true);
        });

        form.show();
        refreshDay(true);
        // Re-check once a minute so the content switches over at sunset while the app is open.
        UITimer.timer(60000, true, form, () -> refreshDay(false));
    }

    @Override
    public void start() {
        boolean resuming = getCurrentForm() != null;
        super.start();
        if (resuming) refreshDay(true);
    }

    /**
     * Works out the current Hebrew day in the background (location lookup can block) and rebuilds
     * the content if the day changed. {@code lookUpLocation} re-queries the device location.
     */
    private void refreshDay(boolean lookUpLocation) {
        if (lookUpLocation) {
            Display.getInstance().scheduleBackgroundTask(() -> {
                updateLocation();
                Display.getInstance().callSerially(() -> applyDay(false));
            });
        } else {
            applyDay(false);
        }
    }

    private void applyDay(boolean force) {
        HalachicDay day = simulator.isEnabled()
                ? HalachicDay.resolve(simulator.millis(), simulator.latitude(), simulator.longitude(),
                        simulator.timeZone())
                : HalachicDay.resolve(System.currentTimeMillis(), latitude, longitude);
        boolean newDate = currentDay == null || currentDay.date.fixed != day.date.fixed;
        // Some wording changes at midday (e.g. Mashiv HaRuach on Shemini Aseret), so rebuild then too.
        boolean dayChanged = force || newDate || currentDay.beforeMidday != day.beforeMidday;
        if (newDate) badDream = false; // a personal, same-day condition
        currentDay = day;
        DayConditions conditions = DayConditions.forDay(day);
        if (badDream) conditions = conditions.with(DayConditions.BAD_DREAM);

        StringBuilder status = new StringBuilder();
        if (simulator.isEnabled()) status.append("SIMULATED — ").append(simulator.describe()).append('\n');
        status.append(day.date.dayName()).append(", ").append(day.date);
        if (day.afterSunset) status.append(" (after sunset)");
        List<String> active = conditions.describe();
        if (badDream) active.add("bad-dream prayer on");
        if (!active.isEmpty()) status.append(" · ").append(join(active));
        if (!simulator.isEnabled()) status.append("\nLocation: ").append(locationSource);
        if (!dayChanged) return;
        // Not shown on screen; written to the log for checking the date calculation.
        com.codename1.io.Log.p("Hebrew day: " + status);
        content.removeAll();
        addContent(content, contentRoot, conditions);
        Form form = content.getComponentForm();
        if (form != null) form.revalidate();
    }

    /** Device location if available, else the last one we saw, else {@link #DEFAULT_LOCATION_NAME}. */
    private void updateLocation() {
        Location loc = null;
        try {
            LocationManager lm = LocationManager.getLocationManager();
            loc = lm.getLastKnownLocation();
            if (loc == null) loc = lm.getCurrentLocationSync(10000);
        } catch (Throwable t) {
            com.codename1.io.Log.e(t);
        }
        if (loc != null && (loc.getLatitude() != 0 || loc.getLongitude() != 0)) {
            latitude = loc.getLatitude();
            longitude = loc.getLongitude();
            locationSource = "device (" + round2(latitude) + ", " + round2(longitude) + ")";
            Storage.getInstance().writeObject(LOCATION_KEY, latitude + "," + longitude);
            return;
        }
        Object stored = Storage.getInstance().readObject(LOCATION_KEY);
        if (stored instanceof String) {
            String s = (String) stored;
            int comma = s.indexOf(',');
            try {
                latitude = Double.parseDouble(s.substring(0, comma));
                longitude = Double.parseDouble(s.substring(comma + 1));
                locationSource = "last known (" + round2(latitude) + ", " + round2(longitude) + ")";
                return;
            } catch (RuntimeException ignored) {
                // fall through to default
            }
        }
        latitude = DEFAULT_LATITUDE;
        longitude = DEFAULT_LONGITUDE;
        locationSource = "default — " + DEFAULT_LOCATION_NAME + " (location unavailable)";
    }

    /** Fills the title bar with {@link #TITLE_BAR_COLOR}, replacing whatever the native theme draws. */
    private static void paintTitleBar(Form form) {
        Component[] parts = {form.getTitleArea(), form.getToolbar(), form.getToolbar().getTitleComponent()};
        for (Component c : parts) {
            if (c != null) fillBackground(c, TITLE_BAR_COLOR);
        }
    }

    /** Paints a component with a solid colour, replacing whatever the native theme draws. */
    private static void fillBackground(Component c, int color) {
        Style s = c.getAllStyles();
        s.setBgImage(null);
        s.setBackgroundType(Style.BACKGROUND_NONE);
        s.setBgColor(color);
        s.setBgTransparency(255);
    }

    private static String round2(double v) {
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    /**
     * Adds the content that applies today. Prayers, sections and lines carrying a
     * {@code "conditional"} tag are skipped unless {@link DayConditions} says that tag is active.
     */
    private void addContent(Container target, Map<String, Object> root, DayConditions conditions) {
        List<?> prayers = root == null ? null : asList(root.get("prayers"));
        if (prayers == null || prayers.isEmpty()) {
            target.add(hebrewLabel("[PLACEHOLDER: user-provided Hebrew content goes here]"));
            return;
        }
        for (Object p : prayers) {
            if (!(p instanceof Map)) continue;
            Map<?, ?> prayer = (Map<?, ?>) p;
            if (!conditions.shouldShow(prayer.get("conditional"))) continue;
            addEnglish(target, asString(prayer.get("instruction")));

            List<?> sections = asList(prayer.get("sections"));
            if (sections == null) continue;
            for (Object s : sections) {
                if (!(s instanceof Map)) continue;
                Map<?, ?> section = (Map<?, ?>) s;
                if (!conditions.shouldShow(section.get("conditional"))) continue;
                addEnglish(target, asString(section.get("instruction")));

                List<?> lines = asList(section.get("lines"));
                if (lines == null) continue;
                for (Object l : lines) {
                    if (!(l instanceof Map)) continue;
                    Map<?, ?> line = (Map<?, ?>) l;
                    if (!conditions.shouldShow(line.get("conditional"))) continue;
                    String text = asString(line.get("text"));
                    if (text == null) continue;
                    if (isTrue(line.get("instruction"))) {
                        addEnglish(target, text);
                    } else {
                        target.add(hebrewLine(text, line.get("substitutions"), conditions));
                    }
                }
            }
        }
    }

    /**
     * Adds an English instruction. Instructions that come one after another (with no Hebrew
     * between them) share a single dropdown rather than each getting its own arrow.
     */
    private void addEnglish(Container target, String text) {
        if (text == null || text.trim().isEmpty()) return;
        int count = target.getComponentCount();
        Component last = count == 0 ? null : target.getComponentAt(count - 1);
        if (last instanceof InstructionDropdown) {
            ((InstructionDropdown) last).append(text);
            return;
        }
        target.add(new InstructionDropdown(text));
    }

    private PlaceholderLabel hebrewLabel(String text) {
        PlaceholderLabel label = new PlaceholderLabel(text);
        label.setRTL(true);
        label.getTextComponent().setRTL(true);
        label.getTextAllStyles().setAlignment(Component.CENTER);
        label.setTextBlockAlign(Component.CENTER);
        label.getAllStyles().setPadding(3, 3, 2, 2);
        return label;
    }

    /**
     * A Hebrew line, applying any active substitutions. Each substitution in the JSON looks like
     * {@code {"conditional": "<id>", "from": "<exact text>", "to": "<replacement>"}}; when the condition
     * is active, the first occurrence of "from" is replaced and the replacement is drawn in red.
     */
    private Component hebrewLine(String text, Object substitutions, DayConditions conditions) {
        List<?> subs = asList(substitutions);
        if (subs == null) return hebrewLabel(text);

        // Segments of [text, changed?] in reading order.
        List<String> parts = new ArrayList<>();
        List<Boolean> changed = new ArrayList<>();
        parts.add(text);
        changed.add(Boolean.FALSE);
        for (Object o : subs) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> sub = (Map<?, ?>) o;
            String from = asString(sub.get("from"));
            String to = asString(sub.get("to"));
            if (from == null || to == null || !conditions.shouldShow(sub.get("conditional"))) continue;
            boolean found = false;
            for (int i = 0; i < parts.size() && !found; i++) {
                if (changed.get(i)) continue;
                String p = parts.get(i);
                int at = p.indexOf(from);
                if (at < 0) continue;
                parts.set(i, p.substring(0, at));
                parts.add(i + 1, to);
                changed.add(i + 1, Boolean.TRUE);
                parts.add(i + 2, p.substring(at + from.length()));
                changed.add(i + 2, Boolean.FALSE);
                found = true;
            }
            if (!found) com.codename1.io.Log.p("Substitution text not found in line: " + from);
        }
        if (!changed.contains(Boolean.TRUE)) return hebrewLabel(text);

        return new HighlightedLine(parts, changed);
    }

    /** Text whose font size follows the pinch gesture. */
    private interface Resizable {
        void applyFontSize(int size);

        /** The size last applied, so text already at the current size is skipped. */
        int appliedSize();
    }

    /**
     * A Hebrew line in which some words are coloured. Codename One labels have a single colour,
     * so the line is laid out word by word in a right-to-left, centred, wrapping flow.
     */
    private final class HighlightedLine extends Container implements Resizable {
        private final List<Label> words = new ArrayList<>();
        private final List<Boolean> wordChanged = new ArrayList<>();
        private int appliedSize;

        HighlightedLine(List<String> parts, List<Boolean> changed) {
            super(new FlowLayout(Component.CENTER));
            setRTL(true);
            getAllStyles().setPadding(3, 3, 2, 2);
            for (int i = 0; i < parts.size(); i++) {
                for (String word : com.codename1.util.StringUtil.tokenize(parts.get(i), ' ')) {
                    if (word.length() == 0) continue;
                    Label l = new Label(word);
                    l.setRTL(true);
                    words.add(l);
                    wordChanged.add(changed.get(i));
                    add(l);
                }
            }
            applyFontSize(fontSize);
        }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = hebrewFont();
            if (font == null) return;
            Font sized = font.derive(size, Font.STYLE_PLAIN);
            int gap = Math.max(1, sized.charWidth(' ') / 2);
            int defaultColor = new Label().getUnselectedStyle().getFgColor();
            for (int i = 0; i < words.size(); i++) {
                Label l = words.get(i);
                l.getAllStyles().setFont(sized);
                l.getAllStyles().setFgColor(wordChanged.get(i) ? SUBSTITUTED_COLOR : defaultColor);
                l.getAllStyles().setPaddingUnit(Style.UNIT_TYPE_PIXELS);
                l.getAllStyles().setPadding(0, 0, gap, gap);
                l.getAllStyles().setMargin(0, 0, 0, 0);
                l.setShouldCalcPreferredSize(true);
            }
            setShouldCalcPreferredSize(true);
            repaint();
        }
    }

    /**
     * Largest allowed size: a sixth of the screen width, so even at the maximum a line still holds
     * a few words and wraps onto following lines rather than running off the screen.
     */
    private static int maxFont() {
        return Math.max(MIN_FONT_CAP, Display.getInstance().getDisplayWidth() / 6);
    }

    private static int clampFont(int size) {
        return Math.max(MIN_FONT, Math.min(maxFont(), size));
    }

    /** Sets a clamped size and resizes the text on screen to it. */
    private void setFontSize(int size) {
        int clamped = clampFont(size);
        if (clamped == fontSize) return;
        fontSize = clamped;
        resizeVisible();
    }

    /**
     * How far beyond the top and bottom of the screen, as a fraction of its height, text is also
     * resized, so lines scrolled in a little way are already at the new size.
     */
    private static final float OFFSCREEN_MARGIN = 0.25f;
    /** Guards against re-entry: restoring the scroll position fires the scroll listener. */
    private boolean resizingVisible;

    /**
     * Brings the text on screen (plus {@link #OFFSCREEN_MARGIN}) to {@link #fontSize} and reflows.
     * Re-wrapping every line of the prayer on each pinch step is what made resizing slow, so text
     * further away keeps its old size until it is scrolled near the screen; the scroll listener
     * calls this again then.
     *
     * <p>The line at the top of the screen is held in place, so lines above it changing height
     * (when scrolling up into stale text, or within the margin) don't make the text jump.
     */
    private void resizeVisible() {
        Form form = content.getComponentForm();
        if (form == null || resizingVisible) return;
        resizingVisible = true;
        try {
            // Shrinking text pulls more lines onto the screen, so repeat until none in view are stale.
            for (int pass = 0; pass < 5; pass++) {
                int top = scroller.getScrollY();
                int height = scroller.getHeight();
                int margin = Math.round(height * OFFSCREEN_MARGIN);
                int from = top - margin;
                int to = top + height + margin;

                Component anchor = null;
                int anchorOffset = 0;
                boolean resized = false;
                for (int i = 0; i < content.getComponentCount(); i++) {
                    Component c = content.getComponentAt(i);
                    int y = content.getY() + c.getY();
                    int bottom = y + c.getHeight();
                    if (anchor == null && bottom > top) {
                        anchor = c;
                        anchorOffset = y - top;
                    }
                    if (y > to) break;
                    if (bottom < from || !(c instanceof Resizable)) continue;
                    Resizable r = (Resizable) c;
                    if (r.appliedSize() == fontSize) continue;
                    r.applyFontSize(fontSize);
                    resized = true;
                }
                if (!resized) break;
                form.revalidate();
                if (anchor != null) scroller.scrollTo(content.getY() + anchor.getY() - anchorOffset);
            }
        } finally {
            resizingVisible = false;
        }
    }

    /** The scrolling area holding the text; exists so {@link #resizeVisible} can set the scroll position. */
    private static final class Scroller extends Container {
        Scroller() {
            super(BoxLayout.y());
            setScrollableY(true);
        }

        void scrollTo(int y) {
            int max = Math.max(0, getScrollDimension().getHeight() - getHeight());
            setScrollY(Math.max(0, Math.min(max, y)));
        }
    }

    private void saveFontSize() {
        Storage.getInstance().writeObject(FONT_KEY, fontSize);
    }

    /**
     * How often, at most, a pinch re-lays out the text. Re-wrapping every line is far too slow to
     * do on each of the ~60 move events a second a pinch produces: they queue up and the text keeps
     * resizing after the fingers stop. Instead the gesture records a target size and the layout
     * catches up to the latest target on this interval.
     */
    private static final int RESIZE_INTERVAL_MS = 50;

    /**
     * Pinch anywhere on the screen resizes the text. Codename One reports a pinch only to
     * the component under the first finger, so it is intercepted here at the Form level.
     */
    private final class PinchZoomForm extends Form {
        private double startDistance = -1;
        private int startFontSize;
        /** Size the gesture is asking for but not yet laid out; -1 when none. */
        private int targetFontSize = -1;
        private boolean resizeScheduled;

        PinchZoomForm(String title) {
            super(title, new BorderLayout());
            setScrollable(false); // the Scroller inside does the scrolling
        }

        @Override
        public void pointerDragged(int[] x, int[] y) {
            if (x.length < 2) {
                endPinch();
                super.pointerDragged(x, y);
                return;
            }
            double dx = x[1] - x[0];
            double dy = y[1] - y[0];
            double distance = Math.sqrt(dx * dx + dy * dy);
            if (distance <= 0) return;
            if (startDistance < 0) {
                // The scale is measured from where the fingers started, against the size
                // at that moment, so the text tracks the fingers smoothly in both directions.
                startDistance = distance;
                startFontSize = currentTarget();
                return;
            }
            requestFontSize((int) Math.round(startFontSize * distance / startDistance));
        }

        /**
         * Trackpad / native magnify gestures (including the desktop simulator) don't arrive as two
         * pointers; Codename One delivers them here instead, walking up from the component under
         * the cursor. Each call is a complete small step, so it scales the current size.
         */
        @Override
        protected boolean pinch(float scale) {
            if (startDistance >= 0 || scale <= 0) return startDistance >= 0; // a touch pinch is in progress
            int base = currentTarget();
            int target = (int) Math.round(base * scale);
            if (target == base && scale != 1f) target += scale > 1 ? 1 : -1;
            requestFontSize(target);
            return true;
        }

        @Override
        public void pointerReleased(int x, int y) {
            endPinch();
            super.pointerReleased(x, y);
        }

        private void endPinch() {
            if (startDistance < 0) return;
            startDistance = -1;
            flushFontSize();
        }

        /** The latest size asked for, including one not yet laid out. */
        private int currentTarget() {
            return targetFontSize >= 0 ? targetFontSize : fontSize;
        }

        /** Records the size the gesture wants and makes sure a layout pass is coming. */
        private void requestFontSize(int size) {
            targetFontSize = clampFont(size);
            if (resizeScheduled) return;
            resizeScheduled = true;
            UITimer.timer(RESIZE_INTERVAL_MS, false, this, () -> {
                resizeScheduled = false;
                if (startDistance >= 0) {
                    // Touch pinch still going: show the latest size; it is saved when the pinch ends.
                    if (targetFontSize >= 0) setFontSize(targetFontSize);
                } else {
                    flushFontSize(); // trackpad steps have no "end" event, so save here
                }
            });
        }

        /** Applies any size not yet shown and stores it. */
        private void flushFontSize() {
            if (targetFontSize < 0) return;
            setFontSize(targetFontSize);
            targetFontSize = -1;
            saveFontSize();
        }
    }

    /** Loads the bundled content JSON (layout: prayers[].sections[].lines[]). */
    private Map<String, Object> loadContent() {
        // Codename One flattens resources on device builds, so the file lives at the resources root.
        try (InputStream input = Display.getInstance().getResourceAsStream(getClass(), "/magen-abraham.json")) {
            if (input == null) return null;
            Reader reader = new InputStreamReader(input, "UTF-8");
            return new JSONParser().parseJSON(reader);
        } catch (Exception e) {
            com.codename1.io.Log.e(e);
            return null;
        }
    }

    private static List<?> asList(Object value) {
        return value instanceof List ? (List<?>) value : null;
    }

    private static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }

    /**
     * A JSON {@code true}. Codename One's JSONParser returns booleans as the String "true" unless
     * {@code JSONParser.setUseBoolean(true)} is set, so both forms are accepted.
     */
    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value) || "true".equals(value);
    }

    // First argument is the font's PostScript name (required by iOS); second is the file in src/main/resources.
    private static final String HEBREW_FONT_NAME = "ToprVilnaDMD-Normal";
    private static final String HEBREW_FONT_FILE = "ToprVilnaDMD-Normal-v2.0.ttf";
    private Font hebrewBaseFont;

    /** Loads the bundled Hebrew font once; falls back to the platform font if it can't be loaded. */
    private Font hebrewFont() {
        if (hebrewBaseFont == null) {
            try {
                hebrewBaseFont = Font.createTrueTypeFont(HEBREW_FONT_NAME, HEBREW_FONT_FILE);
            } catch (Exception e) {
                com.codename1.io.Log.e(e);
            }
            if (hebrewBaseFont == null) {
                hebrewBaseFont = Font.createTrueTypeFont("native:MainRegular", "native:MainRegular");
            }
        }
        return hebrewBaseFont;
    }

    private Font englishBaseFont;

    private Font englishFont() {
        if (englishBaseFont == null) {
            englishBaseFont = Font.createTrueTypeFont("native:MainRegular", "native:MainRegular");
        }
        return englishBaseFont;
    }

    /** English instructions are drawn at this fraction of the Hebrew size, so they read as secondary. */
    private static final float INSTRUCTION_FONT_RATIO = 0.5f;
    /**
     * Smallest size for English instructions. Kept separate from {@link #MIN_FONT} (the Hebrew
     * minimum): at typical Hebrew sizes the ratio gives less than MIN_FONT, so using it here
     * pinned the English at MIN_FONT and changes to the ratio had no effect.
     */
    private static final int MIN_INSTRUCTION_FONT = 8;

    /**
     * An English instruction collapsed behind a ▸ arrow; tapping the arrow opens or
     * closes it. Text is drawn smaller than the Hebrew (see {@link #INSTRUCTION_FONT_RATIO})
     * and scales with it when the user pinches.
     */
    private final class InstructionDropdown extends Container implements Resizable {
        private final Button header = new Button("▸");
        private final SpanLabel body;
        private int appliedSize;

        InstructionDropdown(String text) {
            super(BoxLayout.y());
            header.setUIID("Label");
            header.getAllStyles().setAlignment(Component.LEFT);
            body = new SpanLabel(text);
            body.setHidden(true);
            header.addActionListener(e -> {
                boolean open = body.isHidden();
                body.setHidden(!open);
                header.setText(open ? "▾" : "▸");
                Form f = getComponentForm();
                if (f != null) f.animateLayout(150);
            });
            addAll(header, body);
            applyFontSize(fontSize);
        }

        /** Adds another instruction to this dropdown, on its own line. */
        void append(String text) {
            body.setText(body.getText() + "\n" + text);
            rewrap(body);
        }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = englishFont();
            if (font == null) return;
            Font sized = font.derive(Math.max(MIN_INSTRUCTION_FONT, Math.round(size * INSTRUCTION_FONT_RATIO)),
                    Font.STYLE_PLAIN);
            header.getAllStyles().setFont(sized);
            body.getTextAllStyles().setFont(sized);
            header.setShouldCalcPreferredSize(true);
            rewrap(body);
            repaint();
        }
    }

    /**
     * Makes a SpanLabel re-break its lines for the current font, so text that no longer fits the
     * screen width spills onto the next line. Codename One's TextArea caches its line breaks and
     * only recomputes them when its width or text changes — not its font — so without this the old
     * breaks are kept after a pinch-zoom and enlarged lines run off the edge of the screen.
     */
    private static void rewrap(SpanLabel label) {
        com.codename1.ui.TextArea text = label.getTextComponent();
        text.setText(text.getText()); // clears the cached line breaks
        text.setShouldCalcPreferredSize(true);
        label.setShouldCalcPreferredSize(true);
    }

    /** A SpanLabel (not a Label) so long lines wrap at the screen edge instead of running off. */
    private final class PlaceholderLabel extends SpanLabel implements Resizable {
        private int appliedSize;

        PlaceholderLabel(String text) { super(text); applyFontSize(fontSize); }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = hebrewFont();
            if (font != null) {
                getTextAllStyles().setFont(font.derive(size, Font.STYLE_PLAIN));
                rewrap(this);
                repaint();
            }
        }
    }
}
