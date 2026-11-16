package org.siddur.smart;

import com.codename1.components.SpanLabel;
import com.codename1.io.Storage;
import com.codename1.io.JSONParser;
import com.codename1.location.Location;
import com.codename1.location.LocationManager;
import com.codename1.ui.util.UITimer;
import com.codename1.system.Lifecycle;
import com.codename1.ui.Button;
import com.codename1.ui.Command;
import com.codename1.ui.Graphics;
import com.codename1.ui.Image;
import com.codename1.ui.animations.Motion;
import com.codename1.ui.geom.Dimension;
import com.codename1.ui.Display;
import com.codename1.ui.Container;
import com.codename1.ui.Font;
import com.codename1.ui.Form;
import com.codename1.ui.Component;
import com.codename1.ui.Label;
import com.codename1.ui.Toolbar;
import com.codename1.ui.layouts.BorderLayout;
import com.codename1.ui.layouts.BoxLayout;
import com.codename1.ui.layouts.FlowLayout;
import com.codename1.ui.spinner.Picker;
import com.codename1.l10n.SimpleDateFormat;
import com.codename1.ui.plaf.Style;
import com.codename1.ui.plaf.UIManager;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * Shows the prayer content that applies on the current Hebrew day (see {@link DayConditions}
 * for which tags are recognised and {@link HalachicDay} for the sunset day boundary).
 */
public class MagenAbrahamSiddur extends Lifecycle {
    private static final String FONT_KEY = "siddur.fontSize";
    private static final int MIN_FONT = 18;
    /** The maximum size never drops below this, even on a narrow screen. */
    private static final int MIN_FONT_CAP = 48;
    /** Starting size before the user has pinched. */
    private static final int DEFAULT_FONT = 40;
    private static final String LOCATION_KEY = "siddur.lastLocation";
    /** "paged" or "scroll"; missing means paged, the default. */
    private static final String LAYOUT_KEY = "siddur.layout";
    /** Used until the device reports a location. */
    private static final String DEFAULT_LOCATION_NAME = "Brooklyn, NY";
    private static final double DEFAULT_LATITUDE = 40.61;
    private static final double DEFAULT_LONGITUDE = -73.96;

    private int fontSize;
    /** Colour of Hebrew that is included or changed because of the date (conditionals and substitutions). */
    private static final int HIGHLIGHT_COLOR = 0xcc0000;
    /** Pumpkin orange, behind the title bar. */
    private static final int TITLE_BAR_COLOR = 0xff7518;
    /**
     * Behind the prayer text. It must be painted opaque: with a see-through page, each repaint draws
     * over the last frame without clearing it, so after the text shrinks the old, larger rendering
     * stays visible behind the new one. White, to match the theme's dark text and white labels.
     */
    private static final int PAGE_COLOR = 0xffffff;
    /** Blank space below the last line of text, in millimeters. */
    private static final float BOTTOM_SPACE_MM = 20;
    private Map<String, Object> contentRoot;
    /** The prayer text: one child per line or instruction dropdown. */
    private Container content;
    /** Scrolls {@link #content}; resized near what is showing first (see {@link #resizeVisible}, {@link #catchUp}). */
    private Scroller scroller;
    private HalachicDay currentDay;
    private Simulator simulator;
    /** User switched on the bad-dream prayer for today; cleared when the Hebrew date changes. */
    private boolean badDream;
    private volatile double latitude = DEFAULT_LATITUDE;
    private volatile double longitude = DEFAULT_LONGITUDE;
    private volatile String locationSource = "default — " + DEFAULT_LOCATION_NAME;

    /**
     * The prayer services in the side drawer. A prayer or section in the JSON can carry
     * {@code "services": ["shacharit", "mincha"]} (or a single string) to appear only in those
     * services; content without the tag appears in all of them.
     */
    private static final String SHACHARIT = "shacharit", MINCHA = "mincha", ARBIT = "arbit";
    private static final String[] SERVICE_IDS = {SHACHARIT, MINCHA, ARBIT};
    private static final String[] SERVICE_NAMES = {"Shacharit", "Mincha", "Arbit"};
    /** The service on screen; null until picked from the time of day (see {@link #serviceForNow}). */
    private String service;
    private Form mainForm;

    @Override
    public void runApp() {
        Object storedSize = Storage.getInstance().readObject(FONT_KEY);
        fontSize = storedSize instanceof Integer ? (Integer) storedSize : DEFAULT_FONT;
        paged = !"scroll".equals(Storage.getInstance().readObject(LAYOUT_KEY));

        Form form = new PinchZoomForm("Magen Abraham Siddur");
        paintTitleBar(form);
        fillBackground(form, PAGE_COLOR);
        fillBackground(form.getContentPane(), PAGE_COLOR);

        content = new Container(BoxLayout.y());
        // Extra room below the last line so the end of the text isn't flush with the screen edge.
        content.getAllStyles().setPaddingUnit(Style.UNIT_TYPE_DIPS);
        content.getAllStyles().setPaddingBottom(BOTTOM_SPACE_MM);
        // The text scrolls in its own container rather than the form's content pane, because
        // reflowKeepingTop() needs to set the scroll position, which Codename One only allows from
        // inside the scrolling component.
        scroller = new Scroller();
        scroller.add(content);
        scroller.setScrollVisible(!paged);
        // Only noted here: resizing waits until the text is still (see SCROLL_SETTLE_MS).
        scroller.addScrollListener((x, y, oldX, oldY) -> {
            if (adjustingLayout) return;
            lastScrollMillis = System.currentTimeMillis();
            // Moved by something other than a page turn (e.g. a mouse wheel in the simulator).
            if (paged && turn == null) {
                pageBottom = pageEnd(y);
                pageHistory.clear();
            }
        });
        form.add(BorderLayout.CENTER, scroller);
        form.add(BorderLayout.NORTH, buildDateBar());

        contentRoot = loadContent();
        simulator = new Simulator();
        mainForm = form;
        for (int i = 0; i < SERVICE_IDS.length; i++) {
            final String id = SERVICE_IDS[i];
            form.getToolbar().addCommandToSideMenu(SERVICE_NAMES[i], null, evt -> selectService(id));
        }
        form.getToolbar().addCommandToSideMenu("Zmanim", null, evt -> showZmanim());
        form.getToolbar().addCommandToOverflowMenu("Simulator", null,
                evt -> simulator.show(form, () -> {
                    service = null; // re-pick for the simulated time
                    applyDay(true);
                }));
        final Command[] layoutCommand = new Command[1];
        layoutCommand[0] = form.getToolbar().addCommandToOverflowMenu(layoutCommandName(), null, evt -> {
            setPaged(!paged);
            layoutCommand[0].setCommandName(layoutCommandName());
        });
        // Arrow keys turn pages too (handy in the desktop simulator).
        form.addGameKeyListener(Display.GAME_LEFT, evt -> turnPage(NEXT_PAGE_FROM_LEFT));
        form.addGameKeyListener(Display.GAME_RIGHT, evt -> turnPage(!NEXT_PAGE_FROM_LEFT));
        form.getToolbar().addCommandToOverflowMenu("Bad-dream prayer: show / hide", null, evt -> {
            badDream = !badDream;
            applyDay(true);
        });
        // Created here, not in a field initializer, so Codename One is fully started first.
        doNotDisturb = new DoNotDisturb();
        if (doNotDisturb.isSupported()) {
            form.getToolbar().addCommandToOverflowMenu("Do Not Disturb access", null,
                    evt -> doNotDisturb.openSettings());
        }

        form.show();
        refreshDay(true);
        // Re-check once a minute so the content switches over at sunset while the app is open.
        UITimer.timer(60000, true, form, () -> refreshDay(false));
    }

    /** Silences notifications while the app is in the foreground (Android only). */
    private DoNotDisturb doNotDisturb;

    @Override
    public void start() {
        boolean resuming = getCurrentForm() != null;
        super.start();
        if (resuming) {
            service = null; // coming back later: pick the service for the new time of day
            refreshDay(true);
        }
        // Also covers coming back from the settings screen: access is now granted, so it turns on.
        if (doNotDisturb != null) doNotDisturb.turnOn();
    }

    @Override
    public void stop() {
        if (doNotDisturb != null) doNotDisturb.restore();
        super.stop();
    }

    @Override
    public void destroy() {
        if (doNotDisturb != null) doNotDisturb.restore();
        super.destroy();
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
                : HalachicDay.resolve(nowMillis(), latitude, longitude);
        updateDateBar(day);
        boolean newDate = currentDay == null || currentDay.date.fixed != day.date.fixed;
        // Some wording changes at midday (e.g. Mashiv HaRuach on Shemini Aseret), so rebuild then too.
        boolean dayChanged = force || newDate || currentDay.beforeMidday != day.beforeMidday;
        if (service == null) {
            // Picked once (at launch / resume), not on every tick, so the text doesn't switch mid-prayer.
            String picked = serviceForNow();
            dayChanged |= !picked.equals(shownService);
            setService(picked);
        }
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
        abortTurn();
        pageHistory.clear();
        content.removeAll();
        addContent(content, contentRoot, conditions);
        boolean newService = !service.equals(shownService);
        shownService = service;
        Form form = content.getComponentForm();
        if (form != null) form.revalidate();
        // A different service starts at the top; a same-service rebuild (e.g. at sunset) keeps the place.
        if (newService) scroller.scrollTo(0);
        if (paged) showPage(pageStartAt(scroller.getScrollY()), -1);
    }

    /** The service whose content is currently laid out. */
    private String shownService;

    /** Switches to a service chosen from the drawer. */
    private void selectService(String id) {
        boolean changed = !id.equals(shownService);
        setService(id);
        if (changed) applyDay(true);
    }

    private void setService(String id) {
        service = id;
        if (mainForm != null) mainForm.setTitle(serviceName(id));
    }

    private static String serviceName(String id) {
        for (int i = 0; i < SERVICE_IDS.length; i++) {
            if (SERVICE_IDS[i].equals(id)) return SERVICE_NAMES[i];
        }
        return id;
    }

    /** Arbit from shkia until alot, Shacharit until hatzot, then Mincha. */
    private String serviceForNow() {
        long now = nowMillis();
        Zmanim z = zmanimFor(now);
        if (z.hatzotGra < 0) return SHACHARIT; // sun does not rise and set today (polar regions)
        if (now >= z.shkia || now < z.alot) return ARBIT;
        return now < z.hatzotGra ? SHACHARIT : MINCHA;
    }

    /** The moment the app treats as now: the simulator's, else the real time. */
    private long nowMillis() {
        return simulator.isEnabled() ? simulator.millis() : System.currentTimeMillis();
    }

    private Label hebrewDateLabel;
    /** The theme's colour for {@link #hebrewDateLabel}, used when showing today. */
    private int hebrewDateColor;

    /** The bar above the prayer text, showing the Hebrew date. */
    private Container buildDateBar() {
        hebrewDateLabel = new Label();
        hebrewDateColor = hebrewDateLabel.getUnselectedStyle().getFgColor();
        Container bar = BorderLayout.east(hebrewDateLabel);
        fillBackground(bar, DATE_BAR_COLOR);
        return bar;
    }

    /** Light grey behind the date bar, to set it apart from the prayer text. */
    private static final int DATE_BAR_COLOR = 0xf2f2f2;

    /** Brings the date bar in line with {@code day}: red when the simulator is showing another date. */
    private void updateDateBar(HalachicDay day) {
        if (hebrewDateLabel == null) return;
        TimeZone zone = simulator.isEnabled() ? simulator.timeZone() : TimeZone.getDefault();
        Calendar shown = Calendar.getInstance(zone);
        shown.setTime(new Date(nowMillis()));
        Calendar today = Calendar.getInstance();
        boolean isToday = shown.get(Calendar.YEAR) == today.get(Calendar.YEAR)
                && shown.get(Calendar.MONTH) == today.get(Calendar.MONTH)
                && shown.get(Calendar.DAY_OF_MONTH) == today.get(Calendar.DAY_OF_MONTH);

        hebrewDateLabel.getAllStyles().setFgColor(isToday ? hebrewDateColor : HIGHLIGHT_COLOR);
        hebrewDateLabel.setText(day.date + (day.afterSunset ? " (eve)" : ""));
    }

    private Zmanim zmanimFor(long now) {
        return simulator.isEnabled()
                ? Zmanim.compute(now, simulator.latitude(), simulator.longitude(), simulator.timeZone())
                : Zmanim.compute(now, latitude, longitude, TimeZone.getDefault());
    }

    /**
     * Shows zmanim for the current (or simulated) location, starting with today; the date at the
     * top opens a calendar to pick another day.
     */
    private void showZmanim() {
        final double lat = simulator.isEnabled() ? simulator.latitude() : latitude;
        final double lon = simulator.isEnabled() ? simulator.longitude() : longitude;
        final TimeZone zone = simulator.isEnabled() ? simulator.timeZone() : TimeZone.getDefault();

        Form form = new Form("Zmanim", BoxLayout.y());
        form.setScrollableY(true);
        paintTitleBar(form);
        fillBackground(form, PAGE_COLOR);
        fillBackground(form.getContentPane(), PAGE_COLOR);

        Font rowFont = englishFont().derive(Math.max(MIN_FONT, Math.round(fontSize * 0.6f)), Font.STYLE_PLAIN);
        Font smallFont = englishFont().derive(Math.max(MIN_INSTRUCTION_FONT, fontSize / 2), Font.STYLE_PLAIN);

        // The picker works in the device's time zone, so it holds noon on the civil date being shown
        // (noon keeps it clear of DST changes); that date is then read back and used in `zone`.
        Calendar today = Calendar.getInstance(zone);
        today.setTime(new Date(nowMillis()));
        Picker picker = new Picker();
        picker.setType(Display.PICKER_TYPE_DATE);
        picker.setFormatter(new SimpleDateFormat("EEE, MMM d, yyyy"));
        picker.setDate(noonOn(today.get(Calendar.YEAR), today.get(Calendar.MONTH), today.get(Calendar.DAY_OF_MONTH)));
        picker.getAllStyles().setFont(rowFont);
        picker.getAllStyles().setFgColor(TITLE_BAR_COLOR);

        Button todayButton = new Button("Today");
        todayButton.getAllStyles().setFont(smallFont);
        form.add(BorderLayout.center(picker).add(BorderLayout.EAST, todayButton));

        Label hebrewDate = new Label();
        hebrewDate.getAllStyles().setMarginBottom(1);
        form.add(hebrewDate);
        Label place = new Label(simulator.isEnabled() ? "Simulated: " + simulator.describe() : locationSource);
        place.getAllStyles().setFont(smallFont);
        form.add(place);

        Container rows = new Container(BoxLayout.y());
        form.add(rows);
        SpanLabel note = new SpanLabel("Sunrise and sunset are accurate to about a minute.");
        note.getTextAllStyles().setFont(rowFont);
        form.add(note);

        Runnable fill = () -> {
            Calendar picked = Calendar.getInstance();
            picked.setTime(picker.getDate());
            Zmanim z = Zmanim.compute(picked.get(Calendar.YEAR), picked.get(Calendar.MONTH) + 1,
                    picked.get(Calendar.DAY_OF_MONTH), lat, lon, zone);
            hebrewDate.setText(z.date.dayName() + ", " + z.date);
            rows.removeAll();
            for (Zmanim.Zman zman : z.times) {
                Label name = new Label(zman.name);
                Label time = new Label(Zmanim.formatTime(zman.millis, zone));
                name.getAllStyles().setFont(rowFont);
                time.getAllStyles().setFont(rowFont);
                Container row = BorderLayout.center(name).add(BorderLayout.EAST, time);
                row.getAllStyles().setPadding(2, 2, 2, 2);
                rows.add(row);
            }
            form.revalidate();
        };
        picker.addActionListener(evt -> fill.run());
        todayButton.addActionListener(evt -> {
            picker.setDate(noonOn(today.get(Calendar.YEAR), today.get(Calendar.MONTH),
                    today.get(Calendar.DAY_OF_MONTH)));
            fill.run();
        });
        fill.run();

        form.getToolbar().setBackCommand("", Toolbar.BackCommandPolicy.AS_ARROW, evt -> mainForm.showBack());
        form.show();
    }

    /** Noon, device time, on the given date ({@code month} 0-11). */
    private static Date noonOn(int year, int month, int day) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.YEAR, year);
        cal.set(Calendar.MONTH, month);
        cal.set(Calendar.DAY_OF_MONTH, day);
        cal.set(Calendar.HOUR_OF_DAY, 12);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTime();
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
     * {@code "conditional"} tag are skipped unless {@link DayConditions} says that tag is active;
     * Hebrew included because of the date is drawn in {@link #HIGHLIGHT_COLOR} for the first
     * {@link DayConditions#HIGHLIGHT_DAYS} days its condition applies.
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
            if (!inService(prayer.get("services")) || !conditions.shouldShow(prayer.get("conditional"))) continue;
            boolean prayerRecent = conditions.isRecent(prayer.get("conditional"));
            addEnglish(target, asString(prayer.get("instruction")));

            List<?> sections = asList(prayer.get("sections"));
            if (sections == null) continue;
            for (Object s : sections) {
                if (!(s instanceof Map)) continue;
                Map<?, ?> section = (Map<?, ?>) s;
                if (!inService(section.get("services")) || !conditions.shouldShow(section.get("conditional"))) {
                    continue;
                }
                boolean sectionRecent = prayerRecent || conditions.isRecent(section.get("conditional"));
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
                        boolean recent = sectionRecent || conditions.isRecent(line.get("conditional"));
                        target.add(hebrewLine(text, line.get("substitutions"), conditions, recent));
                    }
                }
            }
        }
        if (target.getComponentCount() == 0) {
            target.add(hebrewLabel("[PLACEHOLDER: no " + serviceName(service) + " content yet]"));
        }
    }

    /**
     * Whether content tagged with {@code "services"} (a service id or list of ids) belongs in the
     * service on screen. Untagged content belongs in every service.
     */
    private boolean inService(Object services) {
        if (services == null) return true;
        if (services instanceof String) return ((String) services).equalsIgnoreCase(service);
        List<?> list = asList(services);
        if (list == null) return true;
        for (Object s : list) {
            if (s instanceof String && ((String) s).equalsIgnoreCase(service)) return true;
        }
        return false;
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
        return hebrewLabel(text, false);
    }

    /** A centred Hebrew line; {@code highlight} draws it in {@link #HIGHLIGHT_COLOR}. */
    private PlaceholderLabel hebrewLabel(String text, boolean highlight) {
        PlaceholderLabel label = new PlaceholderLabel(text);
        if (highlight) label.getTextAllStyles().setFgColor(HIGHLIGHT_COLOR);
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
     * is active, the first occurrence of "from" is replaced, and the replacement is drawn in red if
     * the condition is recent ({@link DayConditions#isRecent}). {@code highlight} means the whole
     * line is there because of a recent condition, so all of it is red.
     */
    private Component hebrewLine(String text, Object substitutions, DayConditions conditions, boolean highlight) {
        List<?> subs = asList(substitutions);
        if (subs == null) return hebrewLabel(text, highlight);

        // Segments of [text, changed?, red?] in reading order. Changed text isn't searched again.
        List<String> parts = new ArrayList<>();
        List<Boolean> changed = new ArrayList<>();
        List<Boolean> red = new ArrayList<>();
        parts.add(text);
        changed.add(Boolean.FALSE);
        red.add(Boolean.FALSE);
        for (Object o : subs) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> sub = (Map<?, ?>) o;
            String from = asString(sub.get("from"));
            String to = asString(sub.get("to"));
            if (from == null || to == null || !conditions.shouldShow(sub.get("conditional"))) continue;
            Boolean recent = conditions.isRecent(sub.get("conditional"));
            boolean found = false;
            for (int i = 0; i < parts.size() && !found; i++) {
                if (changed.get(i)) continue;
                String p = parts.get(i);
                int at = p.indexOf(from);
                if (at < 0) continue;
                parts.set(i, p.substring(0, at));
                parts.add(i + 1, to);
                changed.add(i + 1, Boolean.TRUE);
                red.add(i + 1, recent);
                parts.add(i + 2, p.substring(at + from.length()));
                changed.add(i + 2, Boolean.FALSE);
                red.add(i + 2, Boolean.FALSE);
                found = true;
            }
            if (!found) com.codename1.io.Log.p("Substitution text not found in line: " + from);
        }
        if (highlight || !red.contains(Boolean.TRUE)) {
            // All one colour, so a plain label with the substituted text will do.
            StringBuilder joined = new StringBuilder();
            for (String p : parts) joined.append(p);
            return hebrewLabel(joined.toString(), highlight);
        }
        return new HighlightedLine(parts, red);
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
                l.getAllStyles().setFgColor(wordChanged.get(i) ? HIGHLIGHT_COLOR : defaultColor);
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

    /** Sets a clamped size and resizes the text on screen to it; {@link #catchUp} does the rest. */
    private void setFontSize(int size) {
        int clamped = clampFont(size);
        if (clamped == fontSize) return;
        fontSize = clamped;
        resizeVisible();
        scheduleCatchUp(0);
    }

    /**
     * How far beyond the top and bottom of the screen, as a fraction of its height, text is also
     * resized, so lines scrolled in a little way are already at the new size.
     */
    private static final float OFFSCREEN_MARGIN = 0.25f;
    /** Set while we move the scroll position ourselves, so the scroll listener ignores it. */
    private boolean adjustingLayout;

    /**
     * Brings the text on screen (plus {@link #OFFSCREEN_MARGIN}) to {@link #fontSize} and reflows.
     * Re-wrapping every line of the prayer on each pinch step is what made resizing slow, so text
     * further away is left to {@link #catchUp}.
     */
    private void resizeVisible() {
        int height = scroller.getHeight();
        int margin = Math.round(height * OFFSCREEN_MARGIN);
        resizeNear(margin, height + margin);
    }

    /**
     * Brings text from {@code above} pixels above the top of the screen to {@code below} pixels
     * under it to {@link #fontSize}, keeping the top of the screen where it is.
     */
    private void resizeNear(int above, int below) {
        // Shrinking text pulls more lines into range, so repeat until none in range are stale.
        for (int pass = 0; pass < 5; pass++) {
            int top = scroller.getScrollY();
            List<Resizable> stale = staleBetween(top - above, top + below);
            if (stale.isEmpty()) return;
            reflowKeepingTop(stale);
        }
    }

    /** Text overlapping content-space {@code from}..{@code to} that isn't at {@link #fontSize}. */
    private List<Resizable> staleBetween(int from, int to) {
        List<Resizable> stale = new ArrayList<>();
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int y = content.getY() + c.getY();
            if (y > to) break;
            if (y + c.getHeight() >= from) addIfStale(stale, c);
        }
        return stale;
    }

    private void addIfStale(List<Resizable> list, Component c) {
        if (c instanceof Resizable && ((Resizable) c).appliedSize() != fontSize) list.add((Resizable) c);
    }

    /**
     * Applies {@link #fontSize} to {@code items} and reflows. The line at the top of the screen is
     * held in place, so lines above it changing height don't make the text jump.
     */
    private void reflowKeepingTop(List<Resizable> items) {
        Form form = content.getComponentForm();
        if (form == null || items.isEmpty()) return;
        adjustingLayout = true;
        try {
            int top = scroller.getScrollY();
            Component anchor = null;
            int anchorOffset = 0;
            for (int i = 0; i < content.getComponentCount(); i++) {
                Component c = content.getComponentAt(i);
                int y = content.getY() + c.getY();
                if (y + c.getHeight() > top) {
                    anchor = c;
                    anchorOffset = y - top;
                    break;
                }
            }
            for (Resizable r : items) {
                // Text above the screen changing height moves the pages already turned through.
                Component c = (Component) r;
                if (content.getY() + c.getY() < top) pageHistory.clear();
                r.applyFontSize(fontSize);
            }
            form.revalidate();
            if (anchor != null) {
                int newTop = content.getY() + anchor.getY() - anchorOffset;
                // A page that starts partway into a paragraph starts on one of its rows; after
                // re-wrapping, the old offset may fall mid-row, so go back to that row's start.
                if (paged && anchorOffset < 0) newTop = rowStartAtOrAbove(anchor, newTop);
                scroller.scrollTo(newTop);
            }
            if (paged && turn == null) pageBottom = pageEnd(scroller.getScrollY());
        } finally {
            adjustingLayout = false;
        }
    }

    /**
     * Resizing is never done while the text is moving. Re-wrapping a paragraph mid-scroll costs a
     * dropped frame, and during a fling Codename One sets the scroll position from its own motion
     * every frame, which undoes the correction in {@link #reflowKeepingTop} and makes the text jump.
     * Text must have been still this long before {@link #catchUp} resumes.
     */
    private static final int SCROLL_SETTLE_MS = 200;
    /** Pause between {@link #catchUp} batches, so the app stays responsive. */
    private static final int CATCH_UP_INTERVAL_MS = 30;
    private long lastScrollMillis;
    private boolean catchUpScheduled;
    /** Components resized per {@link #catchUp} step; adjusted to keep each step under a frame or so. */
    private int catchUpBatch = 2;

    private void scheduleCatchUp(int delayMs) {
        Form form = content.getComponentForm();
        if (catchUpScheduled || form == null) return;
        catchUpScheduled = true;
        UITimer.timer(Math.max(1, delayMs), false, form, this::catchUp);
    }

    /**
     * After a pinch, brings the rest of the text to the new size a few components at a time,
     * nearest the screen first, while the text is still. Usually done within a second or two,
     * before the reader scrolls far.
     */
    private void catchUp() {
        catchUpScheduled = false;
        Form form = content.getComponentForm();
        if (form == null) return;
        if (form instanceof PinchZoomForm && ((PinchZoomForm) form).isPinching()) {
            scheduleCatchUp(CATCH_UP_INTERVAL_MS); // the size is still changing
            return;
        }
        if (turn != null) {
            scheduleCatchUp(SCROLL_SETTLE_MS); // a page is being turned
            return;
        }
        long sinceScroll = System.currentTimeMillis() - lastScrollMillis;
        if (sinceScroll < SCROLL_SETTLE_MS) {
            scheduleCatchUp((int) (SCROLL_SETTLE_MS - sinceScroll));
            return;
        }
        long started = System.currentTimeMillis();
        resizeVisible(); // text scrolled into view at the old size goes first
        List<Resizable> batch = nearestStale(catchUpBatch);
        if (batch.isEmpty()) return;
        reflowKeepingTop(batch);
        long took = System.currentTimeMillis() - started;
        if (took < 8 && catchUpBatch < 32) catchUpBatch *= 2;
        else if (took > 20 && catchUpBatch > 1) catchUpBatch /= 2;
        scheduleCatchUp(CATCH_UP_INTERVAL_MS);
    }

    /** Up to {@code max} components not at {@link #fontSize}, working outwards from the top of the screen. */
    private List<Resizable> nearestStale(int max) {
        List<Resizable> found = new ArrayList<>();
        int count = content.getComponentCount();
        int top = scroller.getScrollY();
        int start = 0;
        while (start < count) {
            Component c = content.getComponentAt(start);
            if (content.getY() + c.getY() + c.getHeight() > top) break;
            start++;
        }
        for (int below = start, above = start - 1; found.size() < max && (below < count || above >= 0);
                below++, above--) {
            if (below < count) addIfStale(found, content.getComponentAt(below));
            if (above >= 0 && found.size() < max) addIfStale(found, content.getComponentAt(above));
        }
        return found;
    }

    // ---------------------------------------------------------------------------------------------
    // Page turning. The text stays in the one long column used for scrolling; a page is a
    // screen-high window onto it that starts at the top of a line, and anything below the last
    // whole line is painted over (so it waits for the next page). Turning slides pictures of the
    // two pages sideways, which is cheap to draw, rather than moving the live text.

    /** Turn pages sideways (the default) rather than scrolling the text vertically. */
    private boolean paged;
    /**
     * Pages run right to left, as in a Hebrew book: the next page comes in from the left, so
     * swiping to the right (or pressing the left arrow) turns forward.
     */
    private static final boolean NEXT_PAGE_FROM_LEFT = true;
    /** Content-space y where the page on screen ends; text from here down is hidden. -1 when scrolling. */
    private int pageBottom = -1;
    /** The page turn being dragged or animated; null when none. */
    private PageTurn turn;
    /** Time for a page to slide the full width of the screen. */
    private static final int TURN_MS = 260;
    /** A turn released after sliding this fraction of the width completes; less springs back. */
    private static final float TURN_COMMIT_FRACTION = 0.25f;
    /** Finger speed, in pixels per millisecond, that completes a turn however short the swipe. */
    private static final float TURN_FLING_SPEED = 0.4f;
    /** Movement, in millimetres, before a press counts as a swipe. */
    private static final int SWIPE_SLOP_MM = 2;
    /** Line drawn between the two pages while they slide. */
    private static final int PAGE_EDGE_COLOR = 0xcccccc;

    private static final class PageTurn {
        /** +1 if the pages slide right, -1 if left. */
        final int direction;
        boolean forward;
        /** Top of the page arriving. */
        int newTop;
        final Image from, to;
        /** The page being left, for springing back; shifted if text above it is re-wrapped. */
        int oldTop, oldBottom;
        /** How far, in pixels, the pages have slid (0 to the width of the screen). */
        int offset;
        /** Set once the finger lets go: slides to the end, or back to 0. */
        Motion motion;
        boolean completing;

        PageTurn(int direction, Image from, Image to) {
            this.direction = direction;
            this.from = from;
            this.to = to;
        }
    }

    private String layoutCommandName() {
        return paged ? "Scroll vertically" : "Turn pages (right to left)";
    }

    private void setPaged(boolean on) {
        if (on == paged) return;
        abortTurn();
        int top = scroller.getScrollY();
        paged = on;
        pageHistory.clear();
        Storage.getInstance().writeObject(LAYOUT_KEY, on ? "paged" : "scroll");
        scroller.setScrollVisible(!on);
        // Paged mode adds a screen of room after the text (see Scroller.calcScrollSize).
        scroller.setShouldCalcPreferredSize(true);
        Form form = scroller.getComponentForm();
        if (form != null) form.revalidate();
        if (on) {
            showPage(pageStartAt(top), -1);
        } else {
            pageBottom = -1;
            scroller.scrollTo(top);
            scroller.repaint();
        }
    }

    /**
     * Shows the page starting at content-space {@code top}. {@code bottom} is where it ends, or -1
     * to fit as many whole lines as the screen holds. Returns how far the text moved down because
     * text above the page was re-wrapped to the current size (positions below {@code top} moved
     * by the same amount).
     */
    private int showPage(int top, int bottom) {
        adjustingLayout = true;
        try {
            scroller.scrollTo(top);
        } finally {
            adjustingLayout = false;
        }
        int before = scroller.getScrollY();
        resizeVisible();
        int shift = scroller.getScrollY() - before;
        pageBottom = bottom >= 0 ? bottom + shift : pageEnd(scroller.getScrollY());
        scroller.repaint();
        return shift;
    }

    /** Content-space y of the top of {@code c}, a component anywhere inside {@link #content}. */
    private int contentY(Component c) {
        return c.getAbsoluteY() - content.getAbsoluteY() + content.getY();
    }

    /** Content-space y just below the last line of text. */
    private int contentEnd() {
        int count = content.getComponentCount();
        if (count == 0) return 0;
        Component last = content.getComponentAt(count - 1);
        return content.getY() + last.getY() + last.getHeight();
    }

    /**
     * Content-space tops of the rows of text in {@code c}, in order, so a paragraph too tall for
     * one page can be split between rows. Components that aren't wrapped text have none.
     */
    private List<Integer> rowStarts(Component c) {
        List<Integer> rows = new ArrayList<>();
        if (c instanceof PlaceholderLabel) {
            com.codename1.ui.TextArea text = ((PlaceholderLabel) c).getTextComponent();
            Font font = text.getStyle().getFont();
            if (font == null) return rows;
            int rowHeight = font.getHeight() + text.getRowsGap();
            int first = contentY(text) + text.getStyle().getPaddingTop();
            for (int i = 0; i < text.getLines(); i++) rows.add(first + i * rowHeight);
        } else if (c instanceof HighlightedLine) {
            int last = Integer.MIN_VALUE;
            HighlightedLine line = (HighlightedLine) c;
            for (int i = 0; i < line.getComponentCount(); i++) {
                int y = contentY(line.getComponentAt(i));
                if (y > last) rows.add(y); // words on one row share a top
                last = Math.max(last, y);
            }
        }
        return rows;
    }

    /** The start of the row of {@code c} at or above content-space {@code y}; the top of {@code c} if none. */
    private int rowStartAtOrAbove(Component c, int y) {
        int best = content.getY() + c.getY();
        for (int row : rowStarts(c)) {
            if (row > y) break;
            best = Math.max(best, row);
        }
        return best;
    }

    /** The start of the first row of {@code c} at or below content-space {@code y}; the bottom of {@code c} if none. */
    private int rowStartAtOrBelow(Component c, int y) {
        for (int row : rowStarts(c)) {
            if (row >= y) return row;
        }
        return content.getY() + c.getY() + c.getHeight();
    }

    /** Where a page should start so that content-space {@code y} is on it: the start of the line there. */
    private int pageStartAt(int y) {
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int top = content.getY() + c.getY();
            if (top + c.getHeight() <= y) continue;
            return top >= y ? top : rowStartAtOrAbove(c, y);
        }
        return y;
    }

    /**
     * Where the page starting at {@code top} ends: the first line that doesn't fit whole. A
     * paragraph that runs off the bottom is split between its rows, as in a book, so the page
     * isn't left part empty.
     */
    private int pageEnd(int top) {
        int limit = top + scroller.getHeight();
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int y = content.getY() + c.getY();
            int bottom = y + c.getHeight();
            if (bottom <= top || bottom <= limit) continue;
            List<Integer> rows = rowStarts(c);
            int firstRow = rows.isEmpty() ? y : rows.get(0);
            int row = rowStartAtOrAbove(c, limit); // the row that crosses the bottom of the screen
            if (row > Math.max(top, firstRow)) return row; // at least one row fits here
            return y > top ? y : limit;
        }
        return limit;
    }

    /**
     * Tops of the pages turned forward from, most recent last, so turning back returns to exactly
     * the pages already seen. Cleared when the text is re-wrapped and those positions move.
     */
    private final List<Integer> pageHistory = new ArrayList<>();

    /** Where the page before the one starting at {@code top} starts, so that it ends at {@code top}. */
    private int pageTopBefore(int top) {
        int limit = top - scroller.getHeight();
        if (limit <= 0) return 0;
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int y = content.getY() + c.getY();
            if (y + c.getHeight() <= limit) continue;
            int start = y >= limit ? y : rowStartAtOrBelow(c, limit);
            return start < top ? start : limit;
        }
        return limit;
    }

    /** Turns a page with no swipe (arrow keys): slides it all the way. */
    private void turnPage(boolean forward) {
        if (turn != null) finishTurn();
        if (beginTurn(forward)) releaseTurn(true);
    }

    /**
     * Starts turning to the next or previous page: moves to it and takes pictures of the page
     * being left and the one arriving, which slide until {@link #finishTurn}. False at either end.
     */
    private boolean beginTurn(boolean forward) {
        if (!paged || turn != null || scroller.getWidth() <= 0) return false;
        int target;
        int targetBottom;
        if (forward) {
            if (pageBottom < 0 || pageBottom >= contentEnd()) return false;
            target = pageBottom;
            targetBottom = -1;
        } else {
            if (scroller.getScrollY() <= 0) return false;
            resizeNear(scroller.getHeight(), 0); // the page before must be at the current size
            int last = pageHistory.isEmpty() ? -1 : pageHistory.get(pageHistory.size() - 1);
            target = last >= 0 && last < scroller.getScrollY() ? last : pageTopBefore(scroller.getScrollY());
            // Ends where this one starts, so turning forward again comes back to the same page.
            targetBottom = scroller.getScrollY();
        }
        int oldTop = scroller.getScrollY();
        int oldBottom = pageBottom;
        Image from = scroller.snapshot(0);
        // Re-wrapping text above the new page moves everything below it, the old page included.
        int shift = showPage(target, targetBottom);
        Image to = scroller.snapshot(1);

        int direction = forward == NEXT_PAGE_FROM_LEFT ? 1 : -1;
        turn = new PageTurn(direction, from, to);
        turn.forward = forward;
        turn.oldTop = oldTop + shift;
        turn.oldBottom = oldBottom + shift;
        turn.newTop = scroller.getScrollY();
        Form form = scroller.getComponentForm();
        if (form != null) form.registerAnimated(scroller);
        scroller.repaint();
        return true;
    }

    /** Follows the finger: {@code dx} is how far it has moved right since the turn began. */
    private void dragTurn(int dx) {
        if (turn == null || turn.motion != null) return;
        turn.offset = Math.max(0, Math.min(scroller.getWidth(), dx * turn.direction));
        scroller.repaint();
    }

    /** Lets go of the page: it slides on to the end if {@code complete}, else back to where it was. */
    private void releaseTurn(boolean complete) {
        if (turn == null || turn.motion != null) return;
        int width = scroller.getWidth();
        int dest = complete ? width : 0;
        int duration = Math.max(60, TURN_MS * Math.abs(dest - turn.offset) / Math.max(1, width));
        turn.completing = complete;
        turn.motion = Motion.createEaseOutMotion(turn.offset, dest, duration);
        turn.motion.start();
        scroller.repaint();
    }

    /** Ends the turn at once: on the new page if it was completing, else back on the old one. */
    private void finishTurn() {
        PageTurn t = turn;
        if (t == null) return;
        turn = null;
        // Put the text exactly at the page landed on, in case anything moved it during the slide.
        adjustingLayout = true;
        try {
            scroller.scrollTo(t.completing ? t.newTop : t.oldTop);
        } finally {
            adjustingLayout = false;
        }
        if (!t.completing) {
            pageBottom = t.oldBottom;
        } else if (t.forward) {
            pageHistory.add(t.oldTop);
        } else {
            int last = pageHistory.size() - 1;
            if (last >= 0 && pageHistory.get(last) == t.newTop) pageHistory.remove(last);
            else pageHistory.clear(); // came back to a page not in the history: it no longer applies
        }
        lastScrollMillis = System.currentTimeMillis(); // let catchUp wait for things to settle
        Form form = scroller.getComponentForm();
        // Not from inside animate(), which the form is iterating over.
        if (form != null) Display.getInstance().callSerially(() -> {
            if (turn == null) form.deregisterAnimated(scroller);
        });
        scroller.repaint();
    }

    /**
     * Wheel or trackpad movement, in millimetres, that turns a page. A wheel scrolled down, or a
     * trackpad pushed toward the next page, turns forward.
     */
    private static final int WHEEL_TURN_MM = 4;
    /** A pause this long ends one wheel / trackpad gesture; each gesture turns at most one page. */
    private static final int WHEEL_GESTURE_GAP_MS = 250;
    private int wheelX, wheelY;
    private long wheelTime;
    private boolean wheelTurned;

    /** Paged mode: adds up a wheel / trackpad gesture and turns one page once it is big enough. */
    private void wheelPage(int dx, int dy) {
        long now = System.currentTimeMillis();
        if (now - wheelTime > WHEEL_GESTURE_GAP_MS) {
            wheelX = 0;
            wheelY = 0;
            wheelTurned = false;
        }
        wheelTime = now;
        if (wheelTurned) return; // the rest of the gesture, e.g. trackpad momentum, is ignored
        wheelX += dx;
        wheelY += dy;
        int threshold = Display.getInstance().convertToPixels(WHEEL_TURN_MM);
        // Codename One scrolls by (position - delta): a positive delta moves toward the top / left.
        boolean forward;
        if (Math.abs(wheelY) >= threshold && Math.abs(wheelY) >= Math.abs(wheelX)) {
            forward = wheelY < 0;
        } else if (Math.abs(wheelX) >= threshold) {
            forward = (wheelX > 0) == NEXT_PAGE_FROM_LEFT;
        } else {
            return;
        }
        wheelTurned = true;
        turnPage(forward);
    }

    /** Drops any turn in progress, springing back if the finger hadn't let go. */
    private void abortTurn() {
        if (turn != null) finishTurn();
    }



    /** Pictures of the pages for {@link PageTurn}, kept to avoid allocating two screens per turn. */
    private final Image[] pageImages = new Image[2];

    /** The scrolling area holding the text; exists so {@link #reflowKeepingTop} can set the scroll position. */
    private final class Scroller extends Container {
        private int laidOutHeight;

        Scroller() {
            super(BoxLayout.y());
            setScrollableY(true);
        }

        void scrollTo(int y) {
            int max = Math.max(0, getScrollDimension().getHeight() - getHeight());
            setScrollY(Math.max(0, Math.min(max, y)));
        }

        /** In paged mode, a screen of room after the text so the last page can start anywhere. */
        @Override
        protected Dimension calcScrollSize() {
            Dimension size = super.calcScrollSize();
            return paged ? new Dimension(size.getWidth(), size.getHeight() + getHeight()) : size;
        }

        /** Paged mode turns pages instead of scrolling, so drags don't move the text. */
        @Override
        public void pointerDragged(int x, int y) {
            if (!paged) super.pointerDragged(x, y);
        }

        /**
         * Nor does focus: the arrow keys move focus (e.g. onto an instruction arrow), and Codename
         * One then smoothly scrolls to show it, which dragged the text away from the page just
         * turned to and left the screen masked out. In paged mode only page turns move the text.
         */
        @Override
        public void scrollRectToVisible(int x, int y, int width, int height, Component coordinateSpace) {
            if (!paged) super.scrollRectToVisible(x, y, width, height, coordinateSpace);
        }

        /** Nor does a mouse wheel or trackpad: in paged mode it turns a page (see {@link #wheelPage}). */
        @Override
        protected boolean mouseWheel(com.codename1.ui.events.WheelEvent ev) {
            if (!paged) return super.mouseWheel(ev);
            wheelPage(ev.getDeltaX(), ev.getDeltaY());
            return true;
        }

        @Override
        protected void laidOut() {
            super.laidOut();
            // e.g. the screen was rotated: the page holds a different amount now.
            if (paged && turn == null && getHeight() != laidOutHeight) pageBottom = pageEnd(getScrollY());
            laidOutHeight = getHeight();
        }

        @Override
        public boolean animate() {
            boolean scrolling = super.animate();
            PageTurn t = turn;
            if (t == null || t.motion == null) return scrolling;
            t.offset = t.motion.getValue();
            if (t.motion.isFinished()) finishTurn();
            return true;
        }

        /** Coordinates here are scrolled: the visible area starts at (getX() + scrollX, getY() + scrollY). */
        @Override
        public void paint(Graphics g) {
            int left = getX() + getScrollX();
            int top = getY() + getScrollY();
            PageTurn t = turn;
            if (t != null) {
                int width = getWidth();
                int x = left + t.offset * t.direction;
                g.drawImage(t.from, x, top);
                g.drawImage(t.to, x - t.direction * width, top);
                g.setColor(PAGE_EDGE_COLOR);
                int edge = t.direction > 0 ? x : x + width;
                g.fillRect(edge - 1, top, Math.max(2, Display.getInstance().convertToPixels(0.3f)), getHeight());
                return;
            }
            super.paint(g);
            if (paged && pageBottom >= 0) {
                int maskTop = getY() + pageBottom;
                int maskBottom = top + getHeight();
                if (maskTop < maskBottom) {
                    g.setColor(PAGE_COLOR);
                    g.fillRect(left, maskTop, getWidth(), maskBottom - maskTop);
                }
            }
        }

        /** A picture of what is on screen now, drawn into {@link #pageImages}[{@code slot}]. */
        Image snapshot(int slot) {
            int w = getWidth();
            int h = getHeight();
            Image img = pageImages[slot];
            if (img == null || img.getWidth() != w || img.getHeight() != h) {
                img = Image.createImage(w, h, 0xff000000 | PAGE_COLOR);
                pageImages[slot] = img;
            }
            Graphics g = img.getGraphics();
            g.setColor(PAGE_COLOR);
            g.fillRect(0, 0, w, h);
            int dx = getX() + getScrollX();
            int dy = getY() + getScrollY();
            g.translate(-dx, -dy);
            paint(g);
            g.translate(dx, dy);
            return img;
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
     * A pull to the right that starts in the left 1/EDGE_SWIPE_FRACTION of the screen opens the
     * drawer. Codename One's own edge swipe (which drags the drawer out under the finger) only
     * covers the outermost tenth, and on Android with gesture navigation the very edge is taken by
     * the system's Back swipe, so on its own that strip is hard to hit.
     */
    private static final int EDGE_SWIPE_FRACTION = 4;
    /** How far, in millimetres, the finger must move right (and mostly sideways) to open the drawer. */
    private static final int EDGE_SWIPE_MM = 6;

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

        /** Where a press that might be a pull from the left edge started; -1 when there isn't one. */
        private int edgeStartX = -1;
        private int edgeStartY;

        @Override
        public void pointerPressed(int x, int y) {
            int width = Display.getInstance().getDisplayWidth();
            // The outermost strip is left to Codename One's own edge swipe (see EDGE_SWIPE_FRACTION).
            int builtIn = width / UIManager.getInstance().getThemeConstant("sideSwipeSensitiveInt", 10);
            boolean inZone = x >= builtIn && x < width / EDGE_SWIPE_FRACTION;
            boolean menuShowing = getToolbar().isSideMenuShowing();
            // When turning pages, a pull to the right turns forward, so only the built-in strip opens the drawer.
            edgeStartX = inZone && !paged && !menuShowing ? x : -1;
            edgeStartY = y;
            if (turn != null) finishTurn(); // a page still sliding lands at once
            swipeStartX = paged && x >= builtIn && !menuShowing ? x : -1;
            swipeStartY = y;
            swipeX = x;
            swipeTime = System.currentTimeMillis();
            swipeSpeed = 0;
            swiped = false;
            super.pointerPressed(x, y);
        }

        /** Where a press that might become a page swipe started; -1 when there isn't one. */
        private int swipeStartX = -1;
        private int swipeStartY;
        /** Latest finger position and time, and its speed rightwards in pixels per millisecond. */
        private int swipeX;
        private long swipeTime;
        private float swipeSpeed;
        /** This gesture turned (or began turning) a page, so it isn't also a tap on what's under it. */
        private boolean swiped;

        boolean swipedThisGesture() {
            return swiped;
        }

        /**
         * Turns the page under a sideways swipe. Returns true while the swipe is a page turn; an
         * up-and-down movement, or a swipe past the first or last page, isn't one.
         */
        private boolean swipePage(int x, int y) {
            if (swipeStartX < 0) return false;
            long now = System.currentTimeMillis();
            if (now > swipeTime) {
                swipeSpeed = (float) (x - swipeX) / (now - swipeTime);
                swipeX = x;
                swipeTime = now;
            }
            int dx = x - swipeStartX;
            if (turn == null) {
                int dy = Math.abs(y - swipeStartY);
                int slop = Display.getInstance().convertToPixels(SWIPE_SLOP_MM);
                if (dy > slop && dy > Math.abs(dx)) {
                    swipeStartX = -1; // up and down: not a page turn
                    return false;
                }
                if (Math.abs(dx) < slop || Math.abs(dx) < 2 * dy) return false; // not sure yet
                boolean rightward = dx > 0;
                if (!beginTurn(rightward == NEXT_PAGE_FROM_LEFT)) {
                    swipeStartX = -1; // no page that way
                    return false;
                }
                swiped = true;
                swipeStartX = x; // follow the finger from here, so the page doesn't jump
            }
            dragTurn(x - swipeStartX);
            return true;
        }

        /** Finger lifted: finish the turn if it went far enough or fast enough, else spring back. */
        private void releaseSwipe() {
            if (swipeStartX < 0 || turn == null) {
                swipeStartX = -1;
                return;
            }
            swipeStartX = -1;
            boolean far = turn.offset > scroller.getWidth() * TURN_COMMIT_FRACTION;
            boolean flung = swipeSpeed * turn.direction > TURN_FLING_SPEED
                    && System.currentTimeMillis() - swipeTime < 100;
            boolean flungBack = swipeSpeed * turn.direction < -TURN_FLING_SPEED;
            releaseTurn((far || flung) && !flungBack);
        }

        /**
         * Opens the drawer for a pull to the right that started near the left edge. Returns true if
         * it did, so the drag isn't also passed on (it would scroll the text).
         */
        private boolean pulledFromEdge(int x, int y) {
            if (edgeStartX < 0) return false;
            int dx = x - edgeStartX;
            int dy = Math.abs(y - edgeStartY);
            int distance = Display.getInstance().convertToPixels(EDGE_SWIPE_MM);
            if (dy > distance || dx < -distance) {
                edgeStartX = -1; // a scroll, or a pull the other way
                return false;
            }
            if (dx < distance || dx < 2 * dy) return false;
            edgeStartX = -1;
            getToolbar().openSideMenu();
            return true;
        }

        @Override
        public void pointerDragged(int[] x, int[] y) {
            if (x.length < 2) {
                endPinch();
                if (pulledFromEdge(x[0], y[0])) return;
                swipePage(x[0], y[0]);
                // Passed on even during a turn (the text doesn't scroll in paged mode), so the
                // toolbar's own edge swipe and the components' press tracking still work.
                super.pointerDragged(x, y);
                return;
            }
            edgeStartX = -1; // two fingers: a pinch, not a pull
            if (swipeStartX >= 0) {
                swipeStartX = -1; // nor a page turn
                if (turn != null && turn.motion == null) finishTurn();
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
            edgeStartX = -1;
            endPinch();
            releaseSwipe();
            super.pointerReleased(x, y);
        }

        private void endPinch() {
            if (startDistance < 0) return;
            startDistance = -1;
            flushFontSize();
        }

        boolean isPinching() {
            return startDistance >= 0;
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
                Form f = getComponentForm();
                // A swipe that started on the arrow turned the page; it wasn't a tap.
                if (f instanceof PinchZoomForm && ((PinchZoomForm) f).swipedThisGesture()) return;
                boolean open = body.isHidden();
                body.setHidden(!open);
                header.setText(open ? "▾" : "▸");
                if (f == null) return;
                if (paged) {
                    // The page now holds more or fewer lines; re-fit it rather than animate.
                    f.revalidate();
                    pageBottom = pageEnd(scroller.getScrollY());
                    scroller.repaint();
                } else {
                    f.animateLayout(150);
                }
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
