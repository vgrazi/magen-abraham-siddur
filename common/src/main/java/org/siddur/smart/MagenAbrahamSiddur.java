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
import com.codename1.ui.FontImage;
import com.codename1.ui.Font;
import com.codename1.ui.Form;
import com.codename1.ui.Component;
import com.codename1.ui.Label;
import com.codename1.ui.Toolbar;
import com.codename1.ui.layouts.BorderLayout;
import com.codename1.ui.layouts.BoxLayout;
import com.codename1.ui.layouts.FlowLayout;
import com.codename1.ui.layouts.LayeredLayout;
import com.codename1.ui.spinner.Picker;
import com.codename1.l10n.SimpleDateFormat;
import com.codename1.ui.plaf.Style;
import com.codename1.ui.plaf.UIManager;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Hashtable;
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
    /** Blue, behind the title bar. */
    private static final int TITLE_BAR_COLOR = 0x064A75;
    /** The title bar's text and icons, light enough to read on {@link #TITLE_BAR_COLOR}. */
    private static final int TITLE_TEXT_COLOR = 0xffffff;
    /** Behind a title-bar button (drawer, overflow, back) while it is pressed: a lighter {@link #TITLE_BAR_COLOR}. */
    private static final int TITLE_BUTTON_PRESSED_COLOR = 0x2B658A;
    /**
     * Behind the prayer text. It must be painted opaque: with a see-through page, each repaint draws
     * over the last frame without clearing it, so after the text shrinks the old, larger rendering
     * stays visible behind the new one. White, to match the theme's dark text and white labels.
     */
    private static final int PAGE_COLOR = 0xffffff;
    /** Blank space below the last line of text, in millimeters. */
    private static final float BOTTOM_SPACE_MM = 20;
    /**
     * Blank space, in millimeters, between the text and the left and right edges of the screen,
     * and (when turning pages) between the last line of a page and the bottom edge.
     */
    private static final float PAGE_MARGIN_MM = 3;
    /** The prayers listed in the drawer, in order (from {@link #PRAYERS_FILE}). */
    private List<Map<?, ?>> prayers;
    /** Shared prayers by id (from {@link #SHARED_FILE}), pulled in by a section's {@code "include"}. */
    private final java.util.HashMap<String, Map<?, ?>> sharedPrayers = new java.util.HashMap<>();
    /** The prayer text: one child per Hebrew line or block of English instructions. */
    private Container content;
    /** Set when a Hebrew paragraph re-wraps mid-layout; {@link Scroller#laidOut} then lays out again. */
    private boolean paragraphsRewrapped;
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
     * Content files (Codename One flattens resources on device builds, so they live at the
     * resources root). Each prayer in {@link #PRAYERS_FILE} gets a drawer entry and is shown on its
     * own. {@link #SHARED_FILE} holds prayers used inside several of them (the Amidah); a section
     * {@code {"include": "amidah"}} is replaced by that prayer's sections.
     */
    private static final String PRAYERS_FILE = "/magen-abraham-minhah-arbit.json";
    private static final String SHARED_FILE = "/magen-abraham.json";
    /**
     * Prayer ids, which double as service ids: a section in the JSON can carry
     * {@code "services": ["shacharit", "mincha"]} (or a single string) to appear only in those
     * prayers; content without the tag appears in all of them.
     */
    private static final String MINCHA = "mincha", ARBIT = "arbit";
    /** Id of the prayer on screen; null until picked from the time of day (see {@link #serviceForNow}). */
    private String service;
    private Form mainForm;

    @Override
    public void runApp() {
        idleFrameRate = Display.getInstance().getFrameRate();
        Object storedSize = Storage.getInstance().readObject(FONT_KEY);
        fontSize = storedSize instanceof Integer ? (Integer) storedSize : DEFAULT_FONT;
        paged = !"scroll".equals(Storage.getInstance().readObject(LAYOUT_KEY));

        compactTitleBar();
        Form form = new PinchZoomForm("");
        form.getToolbar().setTitleComponent(buildTitle());
        form.getToolbar().setTitleCentered(false); // the section name sits on the left
        paintTitleBar(form);
        fillBackground(form, PAGE_COLOR);
        fillBackground(form.getContentPane(), PAGE_COLOR);

        content = new Container(BoxLayout.y());
        // Extra room below the last line so the end of the text isn't flush with the screen edge.
        content.getAllStyles().setPaddingUnit(Style.UNIT_TYPE_DIPS);
        content.getAllStyles().setPaddingBottom(BOTTOM_SPACE_MM);
        content.getAllStyles().setPaddingLeft(PAGE_MARGIN_MM);
        content.getAllStyles().setPaddingRight(PAGE_MARGIN_MM);
        // The text scrolls in its own container rather than the form's content pane, because
        // reflowKeepingTop() needs to set the scroll position, which Codename One only allows from
        // inside the scrolling component.
        scroller = new Scroller();
        scroller.add(content);
        scroller.setScrollVisible(!paged);
        // Only noted here: resizing waits until the text is still (see SCROLL_SETTLE_MS).
        scroller.addScrollListener((x, y, oldX, oldY) -> {
            // Any move, ours included (page turns, jumps, reflows), can bring another section to the top.
            if (y != oldY) updateSectionTitle();
            // Codename One also reports "scrolls" to the same place for a second or so after a
            // fling comes to rest; they aren't movement, so the text counts as still.
            if (adjustingLayout || (x == oldX && y == oldY)) return;
            lastScrollMillis = System.currentTimeMillis();
            textMoving(); // also covers a fling carrying on after the finger lifts
            schedulePrerender(SCROLL_SETTLE_MS); // draw ahead once the text stops
            // Moved by something other than a page turn (e.g. a mouse wheel in the simulator).
            if (paged && turn == null) {
                pageBottom = pageEnd(y);
                pageHistory.clear();
            }
        });
        form.add(BorderLayout.CENTER, scroller);

        loadContent();
        simulator = new Simulator();
        mainForm = form;
        List<String> drawerNames = new ArrayList<>();
        for (Map<?, ?> prayer : prayers) {
            String id = asString(prayer.get("id"));
            if (id != null) drawerNames.add(serviceName(id));
        }
        drawerNames.add(ZMANIM);
        int drawerFontSize = drawerFontSize(drawerNames);
        Font drawerFont = englishFont().derive(drawerFontSize, Font.STYLE_PLAIN);
        form.getToolbar().addComponentToSideMenu(new DrawerTitle(DRAWER_TITLE, drawerTitleFonts(drawerFontSize)));
        for (Map<?, ?> prayer : prayers) {
            final String id = asString(prayer.get("id"));
            if (id == null) continue;
            addDrawerItem(form, serviceName(id), drawerFont, () -> {
                // Lay out the prayer first, then close: the slide reveals it without stalling mid-way.
                selectService(id);
                form.getToolbar().closeSideMenu();
            });
        }
        addDrawerItem(form, ZMANIM, drawerFont, () -> form.getToolbar().closeSideMenu(this::showZmanim));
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
        openDrawer();
        // Re-check once a minute so the content switches over at sunset while the app is open.
        UITimer.timer(60000, true, form, () -> refreshDay(false));
    }

    /**
     * Opens the prayer drawer over the prayer picked for the time of day. Deferred so the form has
     * finished showing first.
     */
    private void openDrawer() {
        closeSectionDropdown();
        Display.getInstance().callSerially(() -> {
            if (mainForm != null && !mainForm.getToolbar().isSideMenuShowing()) {
                mainForm.getToolbar().openSideMenu();
            }
        });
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
            openDrawer();
        }
        // Also covers coming back from the settings screen: access is now granted, so it turns on.
        if (doNotDisturb != null) doNotDisturb.turnOn();
    }

    @Override
    public void stop() {
        if (doNotDisturb != null) doNotDisturb.restore();
        restoreFrameRate();
        // Frees the text pictures while in the background; the text on screen is drawn again on return.
        if (content != null) releaseTextCache();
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
        HalachicDay clock = dayAt(nowMillis());
        boolean dayChanged = force;
        if (service == null) {
            // Picked once (at launch / resume), not on every tick, so the text doesn't switch mid-prayer.
            String picked = serviceForNow();
            dayChanged |= !picked.equals(shownService);
            setService(picked);
        }
        HalachicDay day = dayForService(clock);
        boolean newDate = currentDay == null || currentDay.date.fixed != day.date.fixed;
        // Some wording changes at midday (e.g. Mashiv HaRuach on Shemini Aseret), so rebuild then too.
        dayChanged |= newDate || currentDay.beforeMidday != day.beforeMidday;
        // A personal, same-day condition: cleared when the real date changes, not on switching to Arbit.
        if (clock.date.fixed != clockDate) badDream = false;
        clockDate = clock.date.fixed;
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
        releaseTextCache();
        closeSectionDropdown(); // its sections are about to be replaced
        content.removeAll();
        addContent(content, conditions);
        boolean newService = !service.equals(shownService);
        shownService = service;
        Form form = content.getComponentForm();
        if (form != null) form.revalidate();
        // A different service starts at the top; a same-service rebuild (e.g. at sunset) keeps the place.
        if (newService) scroller.scrollTo(0);
        if (paged) showPage(pageStartAt(scroller.getScrollY()), -1);
        else schedulePrerender(SCROLL_SETTLE_MS);
        updateSectionTitle();
    }

    /** The Hebrew date by the clock (not {@link #dayForService}) at the last {@link #applyDay}. */
    private long clockDate = Long.MIN_VALUE;

    /** The Hebrew day at {@code millis}, here or at the simulator's place. */
    private HalachicDay dayAt(long millis) {
        return simulator.isEnabled()
                ? HalachicDay.resolve(millis, simulator.latitude(), simulator.longitude(), simulator.timeZone())
                : HalachicDay.resolve(millis, latitude, longitude);
    }

    /**
     * The day whose text the service on screen says. Arbit runs noon to noon: from midday on it
     * uses the Hebrew day that begins at tonight's sunset, and from midnight to midday the one that
     * began last night. Shacharit and Mincha keep the civil day's daytime date until midnight, even
     * after sunset.
     */
    private HalachicDay dayForService(HalachicDay clock) {
        if (clock.sunsetMillis <= 0) return clock; // no sunset today (polar): follow the clock
        if (ARBIT.equals(service)) {
            return clock.afterSunset || clock.beforeMidday ? clock : dayAt(clock.sunsetMillis + 1000);
        }
        return clock.afterSunset ? dayAt(clock.sunsetMillis - 1000) : clock;
    }

    /** The service whose content is currently laid out. */
    private String shownService;

    /** Switches to a service chosen from the drawer. */
    private void selectService(String id) {
        boolean changed = !id.equals(shownService);
        setService(id);
        if (changed) applyDay(true);
    }

    /** The title bar follows once the service's content is laid out (see {@link #updateSectionTitle}). */
    private void setService(String id) {
        service = id;
    }

    /** The prayer's {@code "name"} from the content file, else its id. */
    private String serviceName(String id) {
        Map<?, ?> prayer = prayerById(id);
        String name = prayer == null ? null : asString(prayer.get("name"));
        return name != null ? name : id;
    }

    private Map<?, ?> prayerById(String id) {
        for (Map<?, ?> prayer : prayers) {
            if (id != null && id.equals(prayer.get("id"))) return prayer;
        }
        return null;
    }

    /** Arbit from shkia until alot, otherwise Mincha (there is no Shacharit content yet). */
    private String serviceForNow() {
        long now = nowMillis();
        Zmanim z = zmanimFor(now);
        if (z.hatzotGra < 0) return MINCHA; // sun does not rise and set today (polar regions)
        return now >= z.shkia || now < z.alot ? ARBIT : MINCHA;
    }

    /** The moment the app treats as now: the simulator's, else the real time. */
    private long nowMillis() {
        return simulator.isEnabled() ? simulator.millis() : System.currentTimeMillis();
    }

    /** Blank space, in millimetres, above and below the title bar's text and buttons. */
    private static final float TITLE_BAR_PADDING_MM = 0.8f;
    /** Size, in millimetres, of the drawer and overflow-menu icons in the title bar. */
    private static final String TITLE_ICON_MM = "3.5";
    /** Text size, in millimetres, of the "Minha · Ashre" title and of the sections in its drop-down. */
    private static final float TITLE_FONT_MM = 3f;
    /** Size, in millimetres, of the drop-down arrow after the title. */
    private static final float TITLE_ARROW_MM = 3.5f;
    /** Separates the service name from the section name in the title. */
    private static final String TITLE_SEPARATOR = " · ";

    /**
     * Makes the title bar shorter than the native theme's by trimming the vertical padding of the
     * title and its buttons and shrinking the icons, and narrows the drawer to
     * {@link #DRAWER_WIDTH_PERCENT}. Layered over the native theme (only these values change), so
     * it must run before any form is built.
     */
    private static void compactTitleBar() {
        Hashtable<String, Object> props = new Hashtable<>();
        String pad = TITLE_BAR_PADDING_MM + "," + TITLE_BAR_PADDING_MM + ",1,1"; // top, bottom, left, right
        for (String id : new String[]{"Title", "TitleCommand"}) {
            for (String state : new String[]{".", ".sel#", ".press#"}) {
                props.put(id + state + "padding", pad);
                props.put(id + state + "padUnit", new byte[]{Style.UNIT_TYPE_DIPS, Style.UNIT_TYPE_DIPS,
                        Style.UNIT_TYPE_DIPS, Style.UNIT_TYPE_DIPS});
                // Title text and the drawer / overflow / back icons, readable on the dark bar.
                props.put(id + state + "fgColor", Integer.toHexString(TITLE_TEXT_COLOR));
            }
        }
        // The drawer / overflow / back buttons: the native theme puts a light grey circle behind
        // them, which hides the white icons. Show the bar's navy instead, slightly lighter while pressed.
        for (String state : new String[]{".", ".sel#", ".press#"}) {
            boolean pressed = state.equals(".press#");
            props.put("TitleCommand" + state + "border", com.codename1.ui.plaf.Border.createEmpty());
            props.put("TitleCommand" + state + "bgType", Style.BACKGROUND_NONE);
            props.put("TitleCommand" + state + "bgColor", Integer.toHexString(TITLE_BUTTON_PRESSED_COLOR));
            props.put("TitleCommand" + state + "transparency", pressed ? "255" : "0");
            props.put("TitleCommand" + state + "elevation", 0);
            props.put("TitleCommand" + state + "surface", Boolean.FALSE);
        }
        props.put("@menuImageSize", TITLE_ICON_MM);
        props.put("@overflowImageSize", TITLE_ICON_MM);
        // Codename One sizes the drawer by how much of the screen it leaves uncovered.
        String uncovered = String.valueOf(100 - DRAWER_WIDTH_PERCENT);
        for (String key : new String[]{"sideMenuSizePortraitInt", "sideMenuSizeLandscapeInt",
                "sideMenuSizeTabPortraitInt", "sideMenuSizeTabLandscapeInt"}) {
            props.put("@" + key, uncovered);
        }
        UIManager.getInstance().addThemeProps(props);
    }

    /** Width of the prayer drawer, as a percentage of the screen width (phones and tablets alike). */
    private static final int DRAWER_WIDTH_PERCENT = 45;
    /** Largest and smallest text size, in millimetres, for the drawer's entries (see {@link #drawerFontSize}). */
    private static final float DRAWER_FONT_MAX_MM = 3.2f, DRAWER_FONT_MIN_MM = 1.5f;
    /** Space, in millimetres, left and right of each drawer entry. */
    private static final float DRAWER_ITEM_SIDE_MM = 1;
    private static final String ZMANIM = "Zmanim";
    /** The heading at the top of the drawer, one line per entry, in the Hebrew prayer font (see {@link DrawerTitle}). */
    private static final String[] DRAWER_TITLE = {"סידור", "מגן אברהם"};
    /** Size of {@link #DRAWER_TITLE} relative to the drawer's entries (shrunk if a line doesn't fit). */
    private static final float DRAWER_TITLE_RATIO = 2.5f;
    /**
     * Size of each line of {@link #DRAWER_TITLE} relative to the heading's full size
     * ({@link #DRAWER_TITLE_RATIO}): סידור at 85% of מגן אברהם.
     */
    private static final float[] DRAWER_TITLE_LINE_SCALE = {0.85f, 1f};
    /** Gap between the heading's words (e.g. מגן and אברהם), in widths of a normal space. */
    private static final float DRAWER_TITLE_WORD_GAP = 3f;

    /**
     * Width, in pixels, available for text across the drawer. Measured against the narrow
     * (portrait) side of the screen, so it also fits when rotated.
     */
    private static int drawerRoom() {
        Display d = Display.getInstance();
        int screen = Math.min(d.getDisplayWidth(), d.getDisplayHeight());
        return screen * DRAWER_WIDTH_PERCENT / 100 - 2 * d.convertToPixels(DRAWER_ITEM_SIDE_MM)
                - d.convertToPixels(1); // a little slack for the drawer's own edges
    }

    /**
     * The drawer's font size, in pixels: the largest (up to {@link #DRAWER_FONT_MAX_MM}) at which
     * every word of every entry fits across the drawer, so the names wrap between words and never
     * mid-word.
     */
    private int drawerFontSize(List<String> names) {
        Display d = Display.getInstance();
        int room = drawerRoom();
        int min = Math.max(1, d.convertToPixels(DRAWER_FONT_MIN_MM));
        int size = Math.max(min, d.convertToPixels(DRAWER_FONT_MAX_MM));
        while (size > min && widestWord(englishFont().derive(size, Font.STYLE_PLAIN), names) > room) size--;
        return size;
    }

    /**
     * The drawer heading's fonts, one per line: the Hebrew prayer font at {@link #DRAWER_TITLE_RATIO}
     * times the entries' size, scaled per line by {@link #DRAWER_TITLE_LINE_SCALE}, all made smaller
     * together if needed so each line fits across the drawer.
     */
    private Font[] drawerTitleFonts(int entrySize) {
        int room = drawerRoom();
        int min = Math.max(1, Display.getInstance().convertToPixels(DRAWER_FONT_MIN_MM));
        int size = Math.max(min, Math.round(entrySize * DRAWER_TITLE_RATIO));
        while (true) {
            Font[] fonts = new Font[DRAWER_TITLE.length];
            int widest = 0;
            for (int i = 0; i < fonts.length; i++) {
                float scale = i < DRAWER_TITLE_LINE_SCALE.length ? DRAWER_TITLE_LINE_SCALE[i] : 1f;
                fonts[i] = hebrewFont().derive(Math.max(1, Math.round(size * scale)), Font.STYLE_PLAIN);
                widest = Math.max(widest, DrawerTitle.lineWidth(fonts[i], DRAWER_TITLE[i].split(" ")));
            }
            if (size <= min || widest <= room) return fonts;
            size--;
        }
    }

    /**
     * The Hebrew heading at the top of the drawer, each line centred in its own font. Drawn word by
     * word from the right, as the prayer text is, rather than relying on a Label's handling of Hebrew.
     */
    private static final class DrawerTitle extends Component {
        private final String[][] lines;
        private final Font[] fonts;

        DrawerTitle(String[] text, Font[] fonts) {
            lines = new String[text.length][];
            for (int i = 0; i < text.length; i++) lines[i] = text[i].split(" ");
            this.fonts = fonts;
            setUIID("DrawerTitle");
            setFocusable(false);
        }

        /** Space between the heading's words: {@link #DRAWER_TITLE_WORD_GAP} spaces wide. */
        static int wordGap(Font font) {
            return Math.round(font.stringWidth(" ") * DRAWER_TITLE_WORD_GAP);
        }

        static int lineWidth(Font font, String[] words) {
            int width = wordGap(font) * (words.length - 1);
            for (String w : words) width += font.stringWidth(w);
            return width;
        }

        @Override
        protected Dimension calcPreferredSize() {
            Style s = getStyle();
            int widest = 0, height = 0;
            for (int i = 0; i < lines.length; i++) {
                widest = Math.max(widest, lineWidth(fonts[i], lines[i]));
                height += fonts[i].getHeight();
            }
            return new Dimension(widest + s.getHorizontalPadding(), height + s.getVerticalPadding());
        }

        @Override
        public void paint(Graphics g) {
            Style s = getStyle();
            g.setColor(s.getFgColor());
            int inner = getWidth() - s.getHorizontalPadding();
            int y = getY() + s.getPaddingTop();
            for (int i = 0; i < lines.length; i++) {
                String[] words = lines[i];
                Font f = fonts[i];
                g.setFont(f);
                int space = wordGap(f);
                int x = getX() + s.getPaddingLeftNoRTL() + (inner + lineWidth(f, words)) / 2; // right end of the line
                for (String w : words) {
                    x -= f.stringWidth(w);
                    g.drawString(w, x, y);
                    x -= space;
                }
                y += f.getHeight();
            }
        }
    }

    private static int widestWord(Font font, List<String> names) {
        int widest = 0;
        for (String name : names) {
            for (String word : name.split(" ")) widest = Math.max(widest, font.stringWidth(word));
        }
        return widest;
    }

    /** A drawer entry whose name wraps onto more lines when it doesn't fit across the drawer. */
    private void addDrawerItem(Form form, String name, Font font, Runnable action) {
        com.codename1.components.SpanButton item = new com.codename1.components.SpanButton(name, "SideCommandText");
        item.setUIID("SideCommand");
        item.getAllStyles().setPaddingUnit(Style.UNIT_TYPE_DIPS);
        item.getAllStyles().setPaddingLeft(DRAWER_ITEM_SIDE_MM);
        item.getAllStyles().setPaddingRight(DRAWER_ITEM_SIDE_MM);
        item.getTextAllStyles().setFont(font);
        item.setGap(0); // no icon, so no room for one
        item.addActionListener(evt -> action.run());
        form.getToolbar().addComponentToSideMenu(item);
    }

    /** Tapping it drops down the list of sections (see {@link #openSectionDropdown}). */
    private Button sectionButton;

    /** The title: "service · section", a drop-down of the service's sections. */
    private Component buildTitle() {
        sectionButton = new Button("Magen Abraham", "Title");
        sectionButton.getAllStyles().setFont(
                englishFont().derive(Display.getInstance().convertToPixels(TITLE_FONT_MM), Font.STYLE_PLAIN));
        sectionButton.getAllStyles().setAlignment(Component.LEFT);
        sectionButton.getAllStyles().setFgColor(TITLE_TEXT_COLOR); // before the arrow, which takes this colour
        FontImage.setMaterialIcon(sectionButton, FontImage.MATERIAL_ARROW_DROP_DOWN, TITLE_ARROW_MM);
        sectionButton.setTextPosition(Component.LEFT); // the arrow after the name
        // A long title would otherwise scroll sideways (Codename One's ticker) whenever the button
        // has focus, which distracts from the prayer; it stays still and ends in "…" instead.
        sectionButton.setTickerEnabled(false);
        sectionButton.setEndsWith3Points(true);
        sectionButton.addActionListener(evt -> toggleSectionDropdown());

        fillBackground(sectionButton, TITLE_BAR_COLOR);
        return sectionButton;
    }

    /** Where a titled section starts in {@link #content}, for the title bar and the section list. */
    private static final class SectionMark {
        final String title;
        /** First component the section added (a direct child of {@link #content}). */
        final Component first;

        SectionMark(String title, Component first) {
            this.title = title;
            this.first = first;
        }
    }

    /** The service's titled sections in reading order (see {@link #addSections}). */
    private final List<SectionMark> sectionMarks = new ArrayList<>();
    /** What the title bar shows now, so it is only changed when one of them changes. */
    private SectionMark titleMark;
    private String titleService;
    /**
     * The section last jumped to, and the scroll position it left. Near the end of the text in
     * scroll mode the section can't reach the top of the screen, so the title keeps showing it
     * until the text moves.
     */
    private SectionMark jumpedMark;
    private int jumpedScrollY;

    /**
     * The section whose start is at or above the top of the screen (allowing for a little slack),
     * or the first section while above it; null if the service has no titled sections.
     */
    private SectionMark sectionAtTop() {
        if (sectionMarks.isEmpty()) return null;
        int top = scroller.getScrollY() + Display.getInstance().convertToPixels(2);
        int lo = 0, hi = sectionMarks.size() - 1, found = 0;
        while (lo <= hi) { // last mark starting at or above `top`
            int mid = (lo + hi) >>> 1;
            if (content.getY() + sectionMarks.get(mid).first.getY() <= top) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return sectionMarks.get(found);
    }

    /** Shows "service · section" for the text at the top of the screen. Cheap when nothing changed. */
    private void updateSectionTitle() {
        if (sectionButton == null || service == null) return;
        SectionMark mark;
        if (jumpedMark != null && scroller.getScrollY() == jumpedScrollY) {
            mark = jumpedMark;
        } else {
            jumpedMark = null;
            mark = sectionAtTop();
        }
        if (mark == titleMark && service.equals(titleService)) return;
        titleMark = mark;
        titleService = service;
        String name = serviceName(service);
        sectionButton.setText(mark == null ? name : name + TITLE_SEPARATOR + mark.title);
        Form form = sectionButton.getComponentForm();
        if (form != null) form.getToolbar().revalidate();
    }

    /** The open section drop-down (in the form's layered pane, just under the title bar), or null. */
    private Container sectionDropdown;
    /** The form's back command before the drop-down opened; Back closes the drop-down meanwhile. */
    private Command backBeforeDropdown;
    /** How far down the screen, as a percentage of the text area's height, the drop-down may reach. */
    private static final int DROPDOWN_MAX_HEIGHT_PERCENT = 70;
    /** Opacity (0-255) of the shade over the text while the drop-down is open. */
    private static final int DROPDOWN_SHADE_ALPHA = 40;
    /** Width of a picture in the text (see ContentImage), as a percentage of the width of the text. */
    private static final int IMAGE_WIDTH_PERCENT = 95;

    private void toggleSectionDropdown() {
        if (sectionDropdown != null) closeSectionDropdown();
        else openSectionDropdown();
    }

    /**
     * Drops the service's sections down from the title, over the text; picking one jumps to it.
     * Tapping outside the list, tapping the title again, or Back closes it.
     */
    private void openSectionDropdown() {
        if (sectionMarks.isEmpty() || mainForm == null || mainForm.getToolbar().isSideMenuShowing()) return;
        abortTurn();
        // Sized below (see dropdownSize): with no fixed size it grows to fit every section, past the screen.
        final Dimension dropdownSize = new Dimension();
        Container list = new Container(BoxLayout.y(), "SectionDropdown") {
            @Override
            protected Dimension calcPreferredSize() {
                return dropdownSize.getWidth() > 0 ? new Dimension(dropdownSize) : super.calcPreferredSize();
            }

            // Codename One takes the scroll area from calcPreferredSize too, which would make it
            // the fixed size above and leave nothing to scroll; it is the whole list instead.
            @Override
            protected Dimension calcScrollSize() {
                return super.calcPreferredSize();
            }
        };
        list.setScrollableY(true);
        Button current = null;
        for (SectionMark m : sectionMarks) {
            Button item = new Button(m.title, m == titleMark ? "SectionItemCurrent" : "SectionItem");
            // Same size and typeface as the title (the current section in bold).
            item.getAllStyles().setFont(m == titleMark ? titleBoldFont() : sectionButton.getUnselectedStyle().getFont());
            if (m == titleMark) current = item;
            item.addActionListener(evt -> {
                closeSectionDropdown();
                jumpToSection(m);
            });
            list.add(item);
        }

        // Covers the rest of the text: a tap there closes the list instead of reaching the text.
        Button shade = new Button();
        shade.setUIID("Container");
        fillBackground(shade, 0x000000);
        shade.getAllStyles().setBgTransparency(DROPDOWN_SHADE_ALPHA);
        shade.addActionListener(evt -> closeSectionDropdown());

        // The layered pane lies over the text area, so its top is the bottom of the title bar.
        Container text = mainForm.getContentPane();
        int paneW = text.getWidth(), paneH = text.getHeight();
        int width = Math.min(paneW, Math.max(sectionButton.getWidth(), list.getPreferredW()));
        int left = Math.max(0, Math.min(sectionButton.getAbsoluteX() - text.getAbsoluteX(), paneW - width));
        int height = Math.min(list.getPreferredH(), paneH * DROPDOWN_MAX_HEIGHT_PERCENT / 100);
        dropdownSize.setWidth(width);
        dropdownSize.setHeight(height);
        list.setShouldCalcPreferredSize(true);
        Container dropdown = new Container(new LayeredLayout());
        dropdown.add(shade).add(list);
        ((LayeredLayout) dropdown.getLayout()).setInsets(list, "0px auto auto " + left + "px");

        Container layer = mainForm.getLayeredPane(MagenAbrahamSiddur.class, true);
        // The layer starts as a flow layout, which would shrink the shade to nothing; stretch it instead.
        if (!(layer.getLayout() instanceof BorderLayout)) layer.setLayout(new BorderLayout());
        layer.add(BorderLayout.CENTER, dropdown);
        sectionDropdown = dropdown;
        FontImage.setMaterialIcon(sectionButton, FontImage.MATERIAL_ARROW_DROP_UP, TITLE_ARROW_MM);
        backBeforeDropdown = mainForm.getBackCommand();
        mainForm.setBackCommand(new Command("") {
            @Override
            public void actionPerformed(com.codename1.ui.events.ActionEvent evt) {
                closeSectionDropdown();
            }
        });
        mainForm.revalidate();
        if (current != null) list.scrollComponentToVisible(current);
    }

    private Font titleBoldFont;

    /** The title's font in bold, for the current section in the drop-down. */
    private Font titleBoldFont() {
        if (titleBoldFont == null) {
            titleBoldFont = Font.createTrueTypeFont("native:MainBold", "native:MainBold")
                    .derive(Display.getInstance().convertToPixels(TITLE_FONT_MM), Font.STYLE_BOLD);
        }
        return titleBoldFont;
    }

    private void closeSectionDropdown() {
        if (sectionDropdown == null) return;
        Container layer = sectionDropdown.getParent();
        sectionDropdown.remove();
        sectionDropdown = null;
        FontImage.setMaterialIcon(sectionButton, FontImage.MATERIAL_ARROW_DROP_DOWN, TITLE_ARROW_MM);
        if (mainForm != null) {
            mainForm.setBackCommand(backBeforeDropdown);
            backBeforeDropdown = null;
        }
        if (layer != null) layer.repaint();
        scroller.repaint();
    }

    /** Puts the start of {@code mark}'s section at the top of the screen (or page). */
    private void jumpToSection(SectionMark mark) {
        if (mark.first.getParent() != content) return; // the content was rebuilt meanwhile
        abortTurn();
        pageHistory.clear();
        int y = content.getY() + mark.first.getY();
        if (paged) {
            showPage(y, -1);
        } else {
            scroller.scrollTo(y);
            resizeVisible(); // text there may still be at an older size; keeps the section at the top
            scroller.repaint();
            schedulePrerender(SCROLL_SETTLE_MS);
        }
        jumpedMark = mark;
        jumpedScrollY = scroller.getScrollY();
        updateSectionTitle();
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
        restoreFrameRate(); // its timer belongs to the main form, which stops ticking here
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
        // A border is painted instead of the background colour, and Android's native theme gives
        // the title bar one (light grey), which would hide the colour set here.
        s.setBorder(com.codename1.ui.plaf.Border.createEmpty());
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
    private void addContent(Container target, DayConditions conditions) {
        built.clear();
        try {
            addContentParts(target, conditions);
        } finally {
            built.clear(); // only needed while building
        }
    }

    /**
     * Everything {@link #addContent} has added to {@link #content} so far, in order. Kept here
     * because the container can't be asked: while an animation is running (e.g. the drawer
     * sliding open at launch) Codename One holds back additions until it ends, so the container
     * still looks empty mid-build.
     */
    private final List<Component> built = new ArrayList<>();

    /** Adds {@code c} to the end of the content (see {@link #built}). */
    private void addPart(Container target, Component c) {
        target.add(c);
        built.add(c);
    }

    private void addContentParts(Container target, DayConditions conditions) {
        sectionMarks.clear();
        titleMark = null;
        jumpedMark = null;
        instructionStart = 0;
        Map<?, ?> prayer = prayerById(service);
        if (prayer == null) {
            addPart(target, hebrewLabel("[PLACEHOLDER: user-provided Hebrew content goes here]"));
            return;
        }
        if (inService(prayer.get("services")) && conditions.shouldShow(prayer.get("conditional"))) {
            addEnglish(target, asString(prayer.get("instruction")));
            addSections(target, asList(prayer.get("sections")), conditions,
                    conditions.isRecent(prayer.get("conditional")), 0);
        }
        if (built.isEmpty()) {
            addPart(target, hebrewLabel("[PLACEHOLDER: no " + serviceName(service) + " content yet]"));
        }
    }

    /** {@link #addEnglish} doesn't add to instruction blocks before this index in {@link #content}. */
    private int instructionStart;

    /** Guards against an include that (directly or not) includes itself. */
    private static final int MAX_INCLUDE_DEPTH = 4;

    /**
     * Adds the sections that apply today. A section {@code {"include": "<id>"}} is replaced by the
     * sections of that shared prayer; its own {@code services} / {@code conditional} tags, if any,
     * apply to everything it pulls in.
     */
    private void addSections(Container target, List<?> sections, DayConditions conditions,
                             boolean parentRecent, int depth) {
        if (sections == null) return;
        for (Object s : sections) {
            if (!(s instanceof Map)) continue;
            Map<?, ?> section = (Map<?, ?>) s;
            if (!inService(section.get("services")) || !conditions.shouldShow(section.get("conditional"))) {
                continue;
            }
            boolean sectionRecent = parentRecent || conditions.isRecent(section.get("conditional"));
            // The service's own titled sections (not the parts of an included prayer, nor
            // "Click here for more info" drop-downs, nor ones marked "index": false) are listed
            // in the title bar's section menu.
            String title = asString(section.get("title"));
            boolean indexed = depth == 0 && title != null && !title.trim().isEmpty()
                    && !isTrue(section.get("collapse")) && !isFalse(section.get("index"));
            int start = built.size();
            if (indexed) instructionStart = start; // its instructions start a block of their own
            if (isTrue(section.get("collapse")) && title != null && !title.trim().isEmpty()) {
                addDropDown(target, title.trim(), section, conditions, sectionRecent, depth);
            } else {
                addSection(target, section, conditions, sectionRecent, depth);
            }
            if (indexed && built.size() > start) {
                sectionMarks.add(new SectionMark(title.trim(), built.get(start)));
            }
        }
    }

    /**
     * A {@code "collapse": true} section: its {@code title} as a tappable label that shows or hides
     * the rest of the section below it. Closed unless the content says {@code "dropDownClosed": false}.
     * A closed section isn't built until first opened, so hidden text costs nothing at load.
     */
    private void addDropDown(Container target, String label, Map<?, ?> section, DayConditions conditions,
                             boolean sectionRecent, int depth) {
        DropDown dropDown = new DropDown(label, section, conditions, sectionRecent, depth + 1);
        addPart(target, dropDown);
        if (isFalse(section.get("dropDownClosed"))) {
            int start = built.size();
            instructionStart = start;
            addSection(target, section, conditions, sectionRecent, depth + 1);
            dropDown.startOpen(new ArrayList<>(built.subList(start, built.size())));
        }
        // Instructions after it start a new block, not join one inside the drop-down.
        instructionStart = built.size();
    }

    /** Builds a closed drop-down's section on first opening; its components, in order. */
    private List<Component> buildDropDown(Map<?, ?> section, DayConditions conditions, boolean recent, int depth) {
        Container holder = new Container(BoxLayout.y());
        built.clear();
        instructionStart = 0;
        try {
            addSection(holder, section, conditions, recent, depth);
            return new ArrayList<>(built);
        } finally {
            built.clear();
            holder.removeAll(); // they go into the content (see DropDown#toggle)
        }
    }

    /**
     * The label of a {@code "collapse": true} section ("Click here for more info"), styled as a
     * link and sized like the instructions. Tapping it inserts the section's text right after
     * it in {@link #content}, or takes it out again.
     */
    private final class DropDown extends Button implements Resizable {
        private final Map<?, ?> section;
        private final DayConditions conditions;
        private final boolean recent;
        private final int depth;
        /** The section's components, built on first opening and kept for re-opening; null until then. */
        private List<Component> parts;
        private boolean open;
        private int appliedSize;

        DropDown(String label, Map<?, ?> section, DayConditions conditions, boolean recent, int depth) {
            super(label, "DropDownLabel");
            this.section = section;
            this.conditions = conditions;
            this.recent = recent;
            this.depth = depth;
            setTickerEnabled(false);
            addActionListener(evt -> toggle());
            applyFontSize(fontSize);
        }

        /** Already open: {@code built} are the section's components, added after this one. */
        void startOpen(List<Component> built) {
            parts = built;
            open = true;
            updateIcon();
        }

        void toggle() {
            int index = content.getComponentIndex(this);
            if (index < 0) return; // the content was rebuilt meanwhile
            abortTurn();
            if (open) {
                close();
            } else {
                if (parts == null) parts = buildDropDown(section, conditions, recent, depth);
                for (int i = 0; i < parts.size(); i++) content.addComponent(index + 1 + i, parts.get(i));
                open = true;
                updateIcon();
            }
            pageHistory.clear(); // later pages have moved
            Form form = content.getComponentForm();
            if (form != null) form.revalidate();
            if (paged) {
                showPage(scroller.getScrollY(), -1); // same top; the page now ends elsewhere
            } else {
                resizeVisible(); // text re-opened after a pinch may be at an older size
                scroller.repaint();
                schedulePrerender(SCROLL_SETTLE_MS);
            }
            scheduleCatchUp(SCROLL_SETTLE_MS); // and so may the rest of it
            updateSectionTitle();
        }

        /** Takes the section's components (and those of any drop-down open inside it) out of the content. */
        private void close() {
            for (Component c : parts) {
                if (c instanceof DropDown && ((DropDown) c).open) ((DropDown) c).close();
                if (c instanceof HebrewParagraph) ((HebrewParagraph) c).releaseChunks();
                content.removeComponent(c);
            }
            open = false;
            updateIcon();
        }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = englishFont();
            if (font == null) return;
            getAllStyles().setFont(font.derive(englishSize(size), Font.STYLE_PLAIN));
            updateIcon();
            setShouldCalcPreferredSize(true);
        }

        /** ▸ when closed, ▾ when open, the height of the text. */
        private void updateIcon() {
            float pxPerMm = Display.getInstance().convertToPixels(10) / 10f;
            FontImage.setMaterialIcon(this,
                    open ? FontImage.MATERIAL_ARROW_DROP_DOWN : FontImage.MATERIAL_ARROW_RIGHT,
                    englishSize(appliedSize > 0 ? appliedSize : fontSize) / pxPerMm);
        }
    }

    /**
     * A picture from the content file ({@code {"image": "menorah.jpg"}}, a file in the app's
     * resources), centred at {@link #IMAGE_WIDTH_PERCENT} of the width of the text (enlarged if
     * the picture is smaller), or narrower if needed to fit on a page. Decoded only when first laid out, and dropped when taken off the
     * screen (e.g. its drop-down closed), since a decoded picture takes several megabytes.
     */
    private final class ContentImage extends Component {
        private final String file;
        /** The width and page height the height was last measured for; a change (e.g. rotation) re-measures. */
        private int measuredWidth, measuredPage;
        /** The picture as loaded; kept only until it has been scaled. */
        private Image original;
        private Image scaled;
        /** The picture's own size; 0 until loaded, -1 if it couldn't be. */
        private int naturalW, naturalH;

        ContentImage(String file) {
            this.file = file;
            setUIID("ContentImage");
            setFocusable(false);
        }

        private Image load() {
            try (InputStream in = Display.getInstance().getResourceAsStream(getClass(), "/" + file)) {
                if (in != null) return Image.createImage(in);
                com.codename1.io.Log.p("Content: missing image \"" + file + "\"");
            } catch (Exception e) {
                com.codename1.io.Log.e(e);
            }
            return null;
        }

        /** Loads the picture if its size isn't known yet; false if it can't be shown. */
        private boolean ensureSize() {
            if (naturalW == 0) {
                original = load();
                naturalW = original == null ? -1 : original.getWidth();
                naturalH = original == null ? -1 : original.getHeight();
            }
            return naturalW > 0 && naturalH > 0;
        }

        /**
         * Width to draw at, inside {@code width}: {@link #IMAGE_WIDTH_PERCENT} of it, or less if
         * the picture would then be taller than a page (e.g. in landscape).
         */
        private int drawWidth(int width) {
            int w = (width - getStyle().getHorizontalPadding()) * IMAGE_WIDTH_PERCENT / 100;
            int page = pageLimit();
            if (page > 0) w = Math.min(w, (int) ((long) page * naturalW / naturalH));
            return Math.max(1, w);
        }

        /** The tallest the picture may be: a page, less its padding. 0 before the text area is laid out. */
        private int pageLimit() {
            if (scroller == null || scroller.getHeight() <= 0) return 0;
            return Math.max(0, pageHeight() - getStyle().getVerticalPadding());
        }

        private int layoutWidth() {
            if (getWidth() > 0) return getWidth();
            Container parent = getParent();
            if (parent != null && parent.getWidth() > 0) {
                Style p = parent.getStyle();
                return parent.getWidth() - p.getPaddingLeftNoRTL() - p.getPaddingRightNoRTL();
            }
            return Display.getInstance().getDisplayWidth();
        }

        @Override
        protected Dimension calcPreferredSize() {
            int width = layoutWidth();
            measuredWidth = width;
            measuredPage = pageLimit();
            if (!ensureSize()) return new Dimension(width, 0);
            int w = drawWidth(width);
            return new Dimension(width, (int) ((long) w * naturalH / naturalW) + getStyle().getVerticalPadding());
        }

        /**
         * Its height follows the width of the text and the height of a page, so a change in either
         * (the screen rotated or the window resized) means measuring again and one more layout
         * pass, as for a re-wrapped Hebrew paragraph. The text area is laid out before the text,
         * so the page height is already the new one here.
         */
        @Override
        public void setWidth(int width) {
            super.setWidth(width);
            if (width > 0 && (width != measuredWidth || pageLimit() != measuredPage)) {
                setShouldCalcPreferredSize(true);
                paragraphsRewrapped = true;
            }
        }

        @Override
        public void paint(Graphics g) {
            if (!ensureSize()) return;
            int w = drawWidth(getWidth());
            int h = (int) ((long) w * naturalH / naturalW);
            if (scaled == null || scaled.getWidth() != w || scaled.getHeight() != h) {
                Image src = original != null ? original : load();
                if (src == null) return;
                scaled = src.getWidth() == w && src.getHeight() == h ? src : src.scaled(w, h);
                original = null;
            }
            g.drawImage(scaled, getX() + (getWidth() - w) / 2, getY() + getStyle().getPaddingTop());
        }

        @Override
        protected void deinitialize() {
            super.deinitialize();
            scaled = null;
            original = null;
        }
    }

    /** Adds one section that applies today (see {@link #addSections}). */
    private void addSection(Container target, Map<?, ?> section, DayConditions conditions,
                            boolean sectionRecent, int depth) {
        addEnglish(target, asString(section.get("instruction")));

        String include = asString(section.get("include"));
        if (include != null) {
            Map<?, ?> shared = sharedPrayers.get(include);
            if (shared == null || depth >= MAX_INCLUDE_DEPTH) {
                com.codename1.io.Log.p("Content: can't include \"" + include + "\"");
                return;
            }
            addEnglish(target, asString(shared.get("instruction")));
            addSections(target, asList(shared.get("sections")), conditions, sectionRecent, depth + 1);
            return;
        }

        List<?> lines = asList(section.get("lines"));
        if (lines == null) return;
        // "smaller": true (e.g. on each Kaddish) draws the section's Hebrew at SMALLER_FONT_RATIO of the main size.
        boolean smallerSection = isTrue(section.get("smaller"));
        for (Object l : lines) {
            if (!(l instanceof Map)) continue;
            Map<?, ?> line = (Map<?, ?>) l;
            if (!conditions.shouldShow(line.get("conditional"))) continue;
            // "image": "<file>" shows a picture from the resources (e.g. the menorah form of Lamnatseah).
            String image = asString(line.get("image"));
            if (image != null && !image.trim().isEmpty()) {
                addPart(target, new ContentImage(image.trim()));
                continue;
            }
            String text = asString(line.get("text"));
            if (text == null) continue;
            if (isTrue(line.get("instruction"))) {
                addEnglish(target, text);
            } else {
                boolean recent = sectionRecent || conditions.isRecent(line.get("conditional"));
                // "repeat": n shows a line said several times (e.g. 3) n times over.
                int times = repeatCount(line.get("repeat"));
                for (int t = 0; t < times; t++) {
                    Component c = hebrewLine(text, line.get("substitutions"), conditions, recent);
                    // "blankAfter": false runs the next line straight on (e.g. after Adonai sefatai tiftach).
                    if (isFalse(line.get("blankAfter")) && c instanceof HebrewParagraph) {
                        ((HebrewParagraph) c).noBlankAfter();
                    }
                    // "align": "center" centres the line(s) instead of justifying them.
                    if ("center".equals(line.get("align")) && c instanceof HebrewParagraph) {
                        ((HebrewParagraph) c).center();
                    }
                    // ... and on a single line (e.g. Adonai sefatai tiftach) draws just that line smaller.
                    if ((smallerSection || isTrue(line.get("smaller"))) && c instanceof HebrewParagraph) {
                        ((HebrewParagraph) c).scale(SMALLER_FONT_RATIO);
                    }
                    addPart(target, c);
                }
            }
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
     * Adds an English instruction, always shown. Instructions that come one after another (with
     * no Hebrew between them) share one block, each on its own line.
     */
    private void addEnglish(Container target, String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (isSpeakerCue(text)) {
            addPart(target, new SpeakerLabel(text.trim()));
            return;
        }
        int count = built.size();
        // Not into a block from before the current titled section, so a jump to it shows its instructions.
        Component last = count <= instructionStart ? null : built.get(count - 1);
        if (last instanceof InstructionText) {
            ((InstructionText) last).append(text);
            return;
        }
        addPart(target, new InstructionText(text));
    }

    private HebrewParagraph hebrewLabel(String text) {
        return hebrewLabel(text, false);
    }

    /** A Hebrew paragraph in one colour; {@code highlight} draws it in {@link #HIGHLIGHT_COLOR}. */
    private HebrewParagraph hebrewLabel(String text, boolean highlight) {
        List<String> parts = new ArrayList<>();
        parts.add(text);
        List<Boolean> red = new ArrayList<>();
        red.add(highlight);
        return new HebrewParagraph(parts, red);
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
        return new HebrewParagraph(parts, red);
    }

    /** Text whose font size follows the pinch gesture. */
    private interface Resizable {
        void applyFontSize(int size);

        /** The size last applied, so text already at the current size is skipped. */
        int appliedSize();
    }

    /**
     * Whether a word has no letters or digits (e.g. a lone ")" or ":"). Words are drawn one at a
     * time, and Android lays out such a word left to right since nothing in it says otherwise,
     * so a closing ")" came out shaped like an opening one. Hebrew punctuation (maqaf, sof pasuq,
     * geresh, gershayim) counts as neutral; any other non-ASCII character as a letter.
     */
    private static boolean isNeutral(String word) {
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) return false;
            if (c >= 0x80 && c != '־' && c != '׃' && c != '׳' && c != '״') return false;
        }
        return true;
    }

    /**
     * A neutral word as it appears in right-to-left text, ready to be drawn left to right: its
     * characters in reverse order, with brackets mirrored (as the Unicode bidi rules do).
     */
    private static String asRightToLeft(String word) {
        StringBuilder sb = new StringBuilder(word.length());
        for (int i = word.length() - 1; i >= 0; i--) {
            char c = word.charAt(i);
            switch (c) {
                case '(': c = ')'; break;
                case ')': c = '('; break;
                case '[': c = ']'; break;
                case ']': c = '['; break;
                case '<': c = '>'; break;
                case '>': c = '<'; break;
                default: break;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** The second line of each Hebrew paragraph starts this many letters in from the right. */
    private static final int INDENT_CHARS = 5;
    /** The letter whose width counts as one character for {@link #INDENT_CHARS}. */
    private static final char INDENT_LETTER = 'ה';
    /** Extra space between the lines of a Hebrew paragraph, in pixels (as Codename One's TextArea). */
    private static final int HEBREW_ROW_GAP = 2;
    /** Blank lines left after each Hebrew paragraph, at the current font size (so it scales with zoom). */
    private static final int BLANK_LINES_AFTER_PARAGRAPH = 1;
    private int hebrewTextColor = -1;

    /** The theme's normal text colour (the Label style), as the Hebrew had when drawn by labels. */
    private int hebrewTextColor() {
        if (hebrewTextColor < 0) hebrewTextColor = UIManager.getInstance().getComponentStyle("Label").getFgColor();
        return hebrewTextColor;
    }

    /**
     * A Hebrew paragraph, right to left: every line but the last is fully justified (the gaps
     * between words stretched so the line reaches both margins), the last line sits on the right
     * at normal spacing, and the second line starts {@link #INDENT_CHARS} letters in. Each word
     * has its own colour, so date-dependent words can be red.
     * <p>
     * Drawn directly because Codename One's text components can't justify. Word widths are
     * measured once per font size and lines re-broken only when the width or size changes; only
     * the lines inside the clip are drawn.
     * <p>
     * Drawing word by word is too slow to repeat on every frame of a scroll (on Android each word
     * is a separate recorded drawing operation), so when scrolling vertically the text is drawn
     * once into pictures of a few lines each ("chunks", see {@link #TEXT_CHUNKS_PER_SCREEN}) and
     * the pictures are drawn after that. See {@link #useTextCache} for when it draws directly.
     */
    private final class HebrewParagraph extends Component implements Resizable {
        private final String[] words;
        private final boolean[] red;
        /** Words in {@code {braces}} in the content: read but not said (e.g. the count of the spices), drawn small. */
        private final boolean[] small;
        private int appliedSize;
        private Font font;
        /** For {@link #small} words: the English instruction size (see {@link #englishSize}). */
        private Font smallFont;
        /** How far down a small word is drawn so it sits on the same baseline as the others. */
        private int smallDrop;
        /** Per-word widths for {@link #font}; null until measured. */
        private int[] widths;
        private int space, indent, rowHeight;
        /** Index of the first word of each line; only the first {@link #lineCount} are used. */
        private int[] lineStarts = new int[0];
        private int lineCount;
        /** Inner width the lines were broken for; -1 when they must be broken again. */
        private int wrappedWidth = -1;
        /** Lines per cached picture; set when the lines are broken. */
        private int chunkRows = 1;
        /** Cached pictures of the lines, {@link #chunkRows} per picture; null entries not drawn yet. */
        private Image[] chunks;
        /** Pixels held in {@link #chunks}, counted in {@link #textCachePixels}. */
        private long chunkPixels;

        /** {@code parts} in reading order, each drawn red if the matching {@code redParts} entry is true. */
        HebrewParagraph(List<String> parts, List<Boolean> redParts) {
            List<String> w = new ArrayList<>();
            List<Boolean> r = new ArrayList<>();
            List<Boolean> sm = new ArrayList<>();
            boolean inBraces = false; // braces may hold several words: "{a b}"
            for (int i = 0; i < parts.size(); i++) {
                for (String word : com.codename1.util.StringUtil.tokenize(parts.get(i), ' ')) {
                    boolean opens = word.startsWith("{");
                    boolean closes = word.endsWith("}");
                    if (opens) word = word.substring(1);
                    if (closes && word.length() > 0) word = word.substring(0, word.length() - 1);
                    boolean isSmall = inBraces || opens;
                    inBraces = isSmall && !closes;
                    if (word.length() == 0) continue;
                    if (isNeutral(word)) word = asRightToLeft(word);
                    w.add(word);
                    r.add(Boolean.TRUE.equals(redParts.get(i)));
                    sm.add(isSmall);
                }
            }
            words = w.toArray(new String[w.size()]);
            red = new boolean[words.length];
            small = new boolean[words.length];
            for (int i = 0; i < red.length; i++) {
                red[i] = r.get(i);
                small[i] = sm.get(i);
            }
            setUIID("Container");
            // Plain Components take focus by default, and Codename One scrolls to the focused one,
            // which made the text jump (e.g. to near the end) when the drawer closed.
            setFocusable(false);
            getAllStyles().setPaddingUnit(Style.UNIT_TYPE_PIXELS);
            getAllStyles().setPadding(3, 3, 2, 2); // a little room for marks that stick out; the page margin does the rest
            applyFontSize(fontSize);
        }

        @Override
        public int appliedSize() { return appliedSize; }

        /** This paragraph's size as a fraction of the main Hebrew size (e.g. {@link #SMALLER_FONT_RATIO}). */
        private float scale = 1f;

        /** Draws this paragraph at {@code ratio} of the main Hebrew size; it still follows pinch-zoom. */
        void scale(float ratio) {
            scale = ratio;
            applyFontSize(appliedSize);
        }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size; // the main size, compared with fontSize to find text still to resize
            Font base = hebrewFont();
            if (base == null) return;
            int own = Math.max(1, Math.round(size * scale));
            font = base.derive(own, Font.STYLE_PLAIN);
            smallFont = base.derive(englishSize(own), Font.STYLE_PLAIN);
            widths = null; // measured when next laid out
            wrappedWidth = -1;
            releaseChunks();
            setShouldCalcPreferredSize(true);
            repaint();
        }

        private void measure() {
            if (widths != null) return;
            widths = new int[words.length];
            for (int i = 0; i < words.length; i++) widths[i] = (small[i] ? smallFont : font).stringWidth(words[i]);
            smallDrop = font.getAscent() - smallFont.getAscent();
            space = font.charWidth(' ');
            indent = INDENT_CHARS * font.charWidth(INDENT_LETTER);
            rowHeight = font.getHeight() + HEBREW_ROW_GAP;
        }

        /** Breaks the words into lines that fit {@code inner} pixels (less the indent on line 2). */
        private void wrap(int inner) {
            measure();
            if (inner == wrappedWidth) return;
            wrappedWidth = inner;
            releaseChunks();
            chunkRows = Math.max(1, Display.getInstance().getDisplayHeight() / TEXT_CHUNKS_PER_SCREEN / rowHeight);
            if (lineStarts.length < words.length) lineStarts = new int[words.length];
            lineCount = 0;
            int i = 0;
            while (i < words.length) {
                lineStarts[lineCount] = i;
                int room = inner - (lineCount == 1 && !centered ? indent : 0);
                int used = widths[i++]; // a line always takes at least one word
                while (i < words.length && used + space + widths[i] <= room) used += space + widths[i++];
                lineCount++;
            }
        }

        private int innerWidth(int width) {
            Style s = getStyle();
            return width - s.getPaddingLeftNoRTL() - s.getPaddingRightNoRTL();
        }

        /** The width this paragraph will be laid out at: its own, else what its parent offers. */
        private int layoutWidth() {
            if (getWidth() > 0) return getWidth();
            Container parent = getParent();
            if (parent != null && parent.getWidth() > 0) {
                Style p = parent.getStyle();
                return parent.getWidth() - p.getPaddingLeftNoRTL() - p.getPaddingRightNoRTL();
            }
            return Display.getInstance().getDisplayWidth();
        }

        @Override
        protected Dimension calcPreferredSize() {
            int width = layoutWidth();
            if (font == null) return new Dimension(width, 0);
            wrap(innerWidth(width));
            Style s = getStyle();
            return new Dimension(width, s.getPaddingTop() + s.getPaddingBottom() + lineCount * rowHeight + blankAfter());
        }

        /**
         * A new width means new line breaks, and so a new height. This happens mid-layout, e.g.
         * when the scrollbar appears once the text is taller than the screen and the text area
         * narrows: the text area's own height was already worked out from the old heights, so
         * {@link Scroller#laidOut} lays out again (otherwise the last paragraphs are cut off).
         */
        @Override
        public void setWidth(int width) {
            super.setWidth(width);
            if (width > 0 && font != null && innerWidth(width) != wrappedWidth) {
                setShouldCalcPreferredSize(true);
                paragraphsRewrapped = true;
            }
        }

        /** Height of the empty space after the text ({@link #BLANK_LINES_AFTER_PARAGRAPH} lines). */
        int blankAfter() {
            return font == null || !blankLineAfter ? 0 : BLANK_LINES_AFTER_PARAGRAPH * font.getHeight();
        }

        /** False when the content says {@code "blankAfter": false}: the next line follows directly. */
        private boolean blankLineAfter = true;

        void noBlankAfter() {
            blankLineAfter = false;
            setShouldCalcPreferredSize(true);
        }

        /** Set by {@code "align": "center"}: every line centred at normal spacing, none indented or justified. */
        private boolean centered;

        void center() {
            centered = true;
            wrappedWidth = -1; // the second line no longer loses the indent
            releaseChunks();
            setShouldCalcPreferredSize(true);
        }

        /** Content-space tops of the lines, for splitting the paragraph between pages. */
        List<Integer> rowTops(int contentTop) {
            List<Integer> rows = new ArrayList<>();
            int first = contentTop + getStyle().getPaddingTop();
            for (int i = 0; i < lineCount; i++) rows.add(first + i * rowHeight);
            return rows;
        }

        @Override
        public void paint(Graphics g) {
            if (font == null || words.length == 0 || getWidth() <= 0) return;
            wrap(innerWidth(getWidth()));
            int clipTop = g.getClipY();
            int clipBottom = clipTop + g.getClipHeight();
            if (!useTextCache()) {
                drawRows(g, getX(), getY(), clipTop, clipBottom);
                return;
            }
            int count = chunkCount();
            for (int k = 0; k < count; k++) {
                int top = getY() + chunkTop(k);
                if (getY() + chunkBottom(k) <= clipTop) continue;
                if (top >= clipBottom) break;
                g.drawImage(chunkImage(k), getX(), top);
            }
        }

        private int chunkCount() {
            return (lineCount + chunkRows - 1) / chunkRows;
        }

        /** Top of picture {@code k}, relative to the top of this paragraph; the first takes in the padding. */
        private int chunkTop(int k) {
            return k == 0 ? 0 : getStyle().getPaddingTop() + k * chunkRows * rowHeight;
        }

        /**
         * Bottom of picture {@code k}, relative to the top of this paragraph. The last reaches half
         * a line below the text, for marks under the last line; the blank line after the paragraph
         * isn't stored.
         */
        private int chunkBottom(int k) {
            int top = getStyle().getPaddingTop();
            if (k < chunkCount() - 1) return top + (k + 1) * chunkRows * rowHeight;
            return Math.min(getHeight(), top + lineCount * rowHeight + rowHeight / 2);
        }

        /** Picture {@code k} of the text, drawn now if it isn't cached. */
        private Image chunkImage(int k) {
            int count = chunkCount();
            if (chunks == null || chunks.length != count) {
                releaseChunks();
                chunks = new Image[count];
            }
            Image img = chunks[k];
            if (img != null) return img;
            int top = chunkTop(k);
            int w = getWidth();
            int h = Math.max(1, chunkBottom(k) - top);
            img = Image.createImage(w, h, 0xff000000 | PAGE_COLOR);
            Graphics ig = img.getGraphics();
            ig.setAntiAliased(true);
            ig.setAntiAliasedText(true);
            // The lines just outside the picture are drawn too, clipped by its edges: marks above and
            // below the letters (lamed, holam, dagesh under the line) reach into neighbouring lines.
            drawRows(ig, 0, -top, -rowHeight, h + rowHeight);
            chunks[k] = img;
            if (chunkPixels == 0) cachedParagraphs.add(this);
            long pixels = (long) w * h;
            chunkPixels += pixels;
            textCachePixels += pixels;
            trimTextCache();
            return img;
        }

        /** Draws any pictures not yet cached for the part of this paragraph inside content-space {@code from}..{@code to}. */
        boolean prepareChunks(int paragraphTop, int from, int to, long deadline) {
            if (font == null || words.length == 0 || getWidth() <= 0) return true;
            wrap(innerWidth(getWidth()));
            int count = chunkCount();
            for (int k = 0; k < count; k++) {
                if (paragraphTop + chunkBottom(k) <= from) continue;
                if (paragraphTop + chunkTop(k) >= to) break;
                if (chunks != null && chunks.length == count && chunks[k] != null) continue;
                if (System.currentTimeMillis() > deadline) return false;
                chunkImage(k);
            }
            return true;
        }

        /**
         * Drops cached pictures lying wholly outside content-space {@code from}..{@code to}
         * ({@code paragraphTop} is where this paragraph starts). Returns the pixels freed.
         */
        long releaseChunksOutside(int paragraphTop, int from, int to) {
            if (chunks == null) return 0;
            long freed = 0;
            for (int k = 0; k < chunks.length; k++) {
                Image img = chunks[k];
                if (img == null) continue;
                int top = paragraphTop + chunkTop(k);
                if (top < to && top + img.getHeight() > from) continue;
                freed += (long) img.getWidth() * img.getHeight();
                chunks[k] = null;
            }
            chunkPixels -= freed;
            textCachePixels -= freed;
            if (chunkPixels <= 0) {
                chunkPixels = 0;
                chunks = null;
                cachedParagraphs.remove(this);
            }
            return freed;
        }

        /** Drops all the cached pictures (the text changed, or they're no longer needed). */
        void releaseChunks() {
            chunks = null;
            if (chunkPixels == 0) return;
            textCachePixels -= chunkPixels;
            chunkPixels = 0;
            cachedParagraphs.remove(this);
        }

        /**
         * Draws the lines between {@code clipTop} and {@code clipBottom} (in {@code g}'s
         * coordinates), with this paragraph's top left corner at {@code originX}, {@code originY}.
         */
        private void drawRows(Graphics g, int originX, int originY, int clipTop, int clipBottom) {
            Style s = getStyle();
            int inner = innerWidth(getWidth());
            g.setFont(font);
            int right = originX + getWidth() - s.getPaddingRightNoRTL();
            int top = originY + s.getPaddingTop();
            int normal = hebrewTextColor();
            for (int line = 0; line < lineCount; line++) {
                int y = top + line * rowHeight;
                if (y + rowHeight <= clipTop) continue;
                // A line whose top is at the clip's bottom edge isn't drawn (see Scroller.paint).
                if (y >= clipBottom) break;
                int from = lineStarts[line];
                int to = line + 1 < lineCount ? lineStarts[line + 1] : words.length;
                int lineIndent = line == 1 && !centered ? indent : 0;
                int gaps = to - from - 1;
                int used = Math.max(0, gaps) * space;
                for (int k = from; k < to; k++) used += widths[k];
                int extra = 0;
                if (!centered && line < lineCount - 1 && gaps > 0) {
                    extra = Math.max(0, inner - lineIndent - used);
                }
                // Centred: start half the leftover room in from the right.
                int x = right - lineIndent - (centered ? Math.max(0, inner - used) / 2 : 0);
                for (int k = from; k < to; k++) {
                    x -= widths[k];
                    g.setColor(red[k] ? HIGHLIGHT_COLOR : normal);
                    if (small[k]) {
                        g.setFont(smallFont);
                        g.drawString(words[k], x, y + smallDrop);
                        g.setFont(font);
                    } else {
                        g.drawString(words[k], x, y);
                    }
                    if (k + 1 < to) {
                        int gap = k - from; // spread the extra space evenly, remainder included
                        x -= space + extra * (gap + 1) / gaps - extra * gap / gaps;
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Cached pictures of the Hebrew text, so scrolling draws a few pictures per frame instead of
    // every word (see HebrewParagraph). Memory is the trade-off: TEXT_CACHE_SCREENS screens' worth
    // of pixels at most, at 4 bytes a pixel (about 10 MB a screen on a 1080x2400 phone).

    /** Each cached picture holds about this fraction of a screen's height of text (1/n). */
    private static final int TEXT_CHUNKS_PER_SCREEN = 4;
    /** Most pixels kept in cached pictures, in screens. */
    private static final float TEXT_CACHE_SCREENS = 3f;
    /** Text this far (in screens) above and below the screen is drawn ahead while the text is still. */
    private static final float TEXT_PRERENDER_SCREENS = 0.75f;
    /**
     * Over budget, pictures further than this (in screens) from the screen go first. Not less than
     * {@link #TEXT_PRERENDER_SCREENS}, or drawing ahead would throw away what it just drew.
     */
    private static final float TEXT_KEEP_SCREENS = 1f;
    /** Longest a single round of drawing ahead holds up the app before pausing. */
    private static final int PRERENDER_SLICE_MS = 12;

    /** Paragraphs holding cached pictures, and the total pixels in them. */
    private final List<HebrewParagraph> cachedParagraphs = new ArrayList<>();
    private long textCachePixels;
    private boolean prerenderScheduled;

    /**
     * Pictures are used only when scrolling vertically: pages don't move under the finger (a turn
     * slides snapshots), and the page-end clip relies on drawing exactly the rows above it. Nor
     * while pinching, when the size changes every few frames and each picture would be drawn once.
     */
    private boolean useTextCache() {
        if (paged) return false;
        Form form = content.getComponentForm();
        return !(form instanceof PinchZoomForm && ((PinchZoomForm) form).isPinching());
    }

    private long textCacheBudget() {
        Display d = Display.getInstance();
        return (long) (TEXT_CACHE_SCREENS * d.getDisplayWidth() * d.getDisplayHeight());
    }

    /** Over budget, drops the pictures furthest from the screen; never those on it. */
    private void trimTextCache() {
        if (textCachePixels <= textCacheBudget()) return;
        int top = scroller.getScrollY();
        int height = scroller.getHeight();
        int keep = Math.round(height * TEXT_KEEP_SCREENS);
        releaseTextOutside(top - keep, top + height + keep);
        if (textCachePixels > textCacheBudget()) releaseTextOutside(top, top + height);
    }

    /** Drops pictures wholly outside content-space {@code from}..{@code to}. */
    private void releaseTextOutside(int from, int to) {
        // Backwards: a paragraph left with no pictures removes itself from the list.
        for (int i = cachedParagraphs.size() - 1; i >= 0; i--) {
            HebrewParagraph p = cachedParagraphs.get(i);
            p.releaseChunksOutside(content.getY() + p.getY(), from, to);
        }
    }

    /** Drops every cached picture (new content, page mode, or the app going to the background). */
    private void releaseTextCache() {
        for (int i = cachedParagraphs.size() - 1; i >= 0; i--) cachedParagraphs.get(i).releaseChunks();
        cachedParagraphs.clear();
        textCachePixels = 0;
    }

    private void schedulePrerender(int delayMs) {
        Form form = content.getComponentForm();
        if (prerenderScheduled || form == null) return;
        prerenderScheduled = true;
        UITimer.timer(Math.max(1, delayMs), false, form, this::prerender);
    }

    /**
     * While the text is still, draws the pictures for text just above and below the screen, a
     * little at a time, so a scroll or fling finds them ready.
     */
    private void prerender() {
        prerenderScheduled = false;
        if (content.getComponentForm() == null || !useTextCache()) return;
        if (catchUpScheduled) { // sizes are still changing; catchUp calls again when done
            return;
        }
        long now = System.currentTimeMillis();
        long sinceScroll = now - lastScrollMillis;
        if (sinceScroll < SCROLL_SETTLE_MS) {
            schedulePrerender((int) (SCROLL_SETTLE_MS - sinceScroll));
            return;
        }
        long deadline = now + PRERENDER_SLICE_MS;
        int top = scroller.getScrollY();
        int height = scroller.getHeight();
        int margin = Math.round(height * TEXT_PRERENDER_SCREENS);
        // Below the screen first, where reading goes; then above.
        boolean done = prerenderBetween(top, top + height + margin, deadline)
                && prerenderBetween(top - margin, top, deadline);
        if (!done) schedulePrerender(CATCH_UP_INTERVAL_MS);
    }

    /** Draws missing pictures for content-space {@code from}..{@code to}; false if it ran out of time. */
    private boolean prerenderBetween(int from, int to, long deadline) {
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int y = content.getY() + c.getY();
            if (y >= to) break;
            if (y + c.getHeight() <= from || !(c instanceof HebrewParagraph)) continue;
            HebrewParagraph p = (HebrewParagraph) c;
            if (p.appliedSize() != fontSize) continue; // about to be resized (see catchUp)
            if (!p.prepareChunks(y, from, to, deadline)) return false;
        }
        return true;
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

    /**
     * Frames per second while the text moves (scroll, fling, page turn). Codename One draws on its
     * own timer, not in step with the screen: at its default (~66) on a 120 Hz screen, every fifth
     * frame came early, so the text moved in uneven steps. Drawing at the screen's rate evens them
     * out; on a 60 Hz screen the extra frames are just not shown.
     */
    private static final int MOVING_FRAME_RATE = 120;
    /** The text must be still this long before the frame rate drops back, to save battery. */
    private static final int FRAME_RATE_IDLE_MS = 500;
    /** Codename One's own frame rate, used while nothing moves; read at startup. */
    private int idleFrameRate = 66;
    private boolean fastFrames;
    private long lastMotionMillis;

    /** The text is moving, or about to (finger down): draw at {@link #MOVING_FRAME_RATE} for now. */
    private void textMoving() {
        lastMotionMillis = System.currentTimeMillis();
        if (fastFrames || mainForm == null) return;
        fastFrames = true;
        Display.getInstance().setFramerate(MOVING_FRAME_RATE);
        UITimer.timer(FRAME_RATE_IDLE_MS, false, mainForm, this::checkFrameRate);
    }

    /** Drops back to {@link #idleFrameRate} once the text has been still for {@link #FRAME_RATE_IDLE_MS}. */
    private void checkFrameRate() {
        if (!fastFrames) return;
        long still = System.currentTimeMillis() - lastMotionMillis;
        if (still < FRAME_RATE_IDLE_MS || turn != null) {
            UITimer.timer((int) Math.max(50, FRAME_RATE_IDLE_MS - still), false, mainForm, this::checkFrameRate);
            return;
        }
        restoreFrameRate();
    }

    private void restoreFrameRate() {
        if (!fastFrames) return;
        fastFrames = false;
        Display.getInstance().setFramerate(idleFrameRate);
    }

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
        if (batch.isEmpty()) {
            schedulePrerender(0); // all at the new size: draw the pictures around the screen
            return;
        }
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
            releaseTextCache(); // pages are drawn directly (see useTextCache)
            showPage(pageStartAt(top), -1);
        } else {
            pageBottom = -1;
            scroller.scrollTo(top);
            scroller.repaint();
            schedulePrerender(SCROLL_SETTLE_MS);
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
        if (c instanceof HebrewParagraph) return ((HebrewParagraph) c).rowTops(contentY(c));
        List<Integer> rows = new ArrayList<>();
        if (c instanceof SpanLabel) { // English instructions and speaker cues
            com.codename1.ui.TextArea text = ((SpanLabel) c).getTextComponent();
            Font font = text.getStyle().getFont();
            if (font == null) return rows;
            int rowHeight = font.getHeight() + text.getRowsGap();
            int first = contentY(text) + text.getStyle().getPaddingTop();
            for (int i = 0; i < text.getLines(); i++) rows.add(first + i * rowHeight);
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

    /** How much text a page holds: the screen less {@link #PAGE_MARGIN_MM} at the bottom. */
    private int pageHeight() {
        return scroller.getHeight() - Display.getInstance().convertToPixels(PAGE_MARGIN_MM);
    }

    /**
     * Where the page starting at {@code top} ends: the first line that doesn't fit whole. A
     * paragraph that runs off the bottom is split between its rows, as in a book, so the page
     * isn't left part empty.
     */
    private int pageEnd(int top) {
        int limit = top + pageHeight();
        for (int i = 0; i < content.getComponentCount(); i++) {
            Component c = content.getComponentAt(i);
            int y = content.getY() + c.getY();
            // The blank line after a paragraph may fall off the page; only its text has to fit.
            int bottom = y + c.getHeight() - (c instanceof HebrewParagraph ? ((HebrewParagraph) c).blankAfter() : 0);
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
        int limit = top - pageHeight();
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
            if (paragraphsRewrapped) {
                // Paragraphs changed height during this layout (see HebrewParagraph.setWidth), so
                // the text area's height is stale; one more pass with the new heights. Widths don't
                // change on the second pass, so this doesn't repeat.
                paragraphsRewrapped = false;
                setShouldCalcPreferredSize(true); // also re-measures the text area inside
                layoutContainer(); // calls laidOut() again, which does the rest
                return;
            }
            // e.g. the screen was rotated: the page holds a different amount now.
            if (paged && turn == null && getHeight() != laidOutHeight) pageBottom = pageEnd(getScrollY());
            laidOutHeight = getHeight();
            // Sections are only in place once laid out (e.g. a new prayer, or text resized above).
            updateSectionTitle();
        }

        @Override
        public boolean animate() {
            boolean scrolling = super.animate();
            PageTurn t = turn;
            if (t == null || t.motion == null) return scrolling;
            textMoving();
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
            int maskTop = getY() + pageBottom;
            int maskBottom = top + getHeight();
            if (!paged || pageBottom < 0 || maskTop >= maskBottom) {
                super.paint(g);
                return;
            }
            // Clip at the page end rather than only painting over it: marks above the letters
            // (lamed, holam, shin dot) rise above their row's top, so the tips of the next row
            // showed above a mask. A row whose box starts at the clip edge isn't drawn at all.
            int[] clip = g.getClip();
            g.clipRect(left, top, getWidth(), maskTop - top);
            super.paint(g);
            g.setClip(clip);
            g.setColor(PAGE_COLOR);
            g.fillRect(left, maskTop, getWidth(), maskBottom - maskTop);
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
        /**
         * Whether the drawer was closed when this gesture began, so that if it is open when the finger
         * lifts, this gesture pulled it open. See {@link #pointerReleased}.
         */
        private boolean drawerClosedAtPress;

        @Override
        public void pointerPressed(int x, int y) {
            drawerClosedAtPress = !getToolbar().isSideMenuShowing();
            if (sectionDropdown != null) {
                // A tap elsewhere on the title bar (e.g. the drawer button) closes the list first;
                // a tap on the title toggles it itself.
                if (y < getContentPane().getAbsoluteY() && !sectionButton.contains(x, y)) {
                    closeSectionDropdown();
                } else {
                    // On the list or the shade over the text: no page turns, drawer pulls or pinches.
                    edgeStartX = -1;
                    swipeStartX = -1;
                    super.pointerPressed(x, y);
                    return;
                }
            }
            textMoving(); // be at full frame rate from the first movement of the finger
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
            super.pointerPressed(x, y);
        }

        /** Where a press that might become a page swipe started; -1 when there isn't one. */
        private int swipeStartX = -1;
        private int swipeStartY;
        /** Latest finger position and time, and its speed rightwards in pixels per millisecond. */
        private int swipeX;
        private long swipeTime;
        private float swipeSpeed;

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
            if (sectionDropdown != null) {
                super.pointerDragged(x, y); // scrolls the list (see pointerPressed)
                return;
            }
            textMoving();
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
            // Codename One closes an open drawer whenever the finger lifts to the right of it, as if
            // the text beside it had been tapped. A pull that opens the drawer easily ends there, and
            // the drawer would snap shut, so for that pull the lift counts as on the drawer's edge and
            // the drawer finishes opening. Only for a pull: when the press was on an open drawer, it may
            // have been on an entry, and a lift moved back onto that entry would select it.
            if (drawerClosedAtPress && getToolbar().isSideMenuShowing()) {
                x = Math.min(x, drawerWidth() - 1);
            }
            drawerClosedAtPress = false;
            super.pointerReleased(x, y);
        }

        /** The open drawer's width in pixels, worked out the way Codename One sizes it (see {@link #DRAWER_WIDTH_PERCENT}). */
        private int drawerWidth() {
            return Display.getInstance().getDisplayWidth() * DRAWER_WIDTH_PERCENT / 100;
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

    /** Loads the drawer prayers and the shared prayers (layout: prayers[].sections[].lines[]). */
    private void loadContent() {
        prayers = prayersIn(SHARED_FILE);
        for (Map<?, ?> prayer : prayers) {
            String id = asString(prayer.get("id"));
            if (id != null) sharedPrayers.put(id, prayer);
        }
        prayers = prayersIn(PRAYERS_FILE);
    }

    /** The prayers in a bundled content file; empty if it is missing or can't be read. */
    private List<Map<?, ?>> prayersIn(String file) {
        List<Map<?, ?>> result = new ArrayList<>();
        try (InputStream input = Display.getInstance().getResourceAsStream(getClass(), file)) {
            if (input == null) {
                com.codename1.io.Log.p("Content file missing: " + file);
                return result;
            }
            Map<String, Object> root = new JSONParser().parseJSON(new InputStreamReader(input, "UTF-8"));
            List<?> list = asList(root.get("prayers"));
            if (list != null) {
                for (Object p : list) {
                    if (p instanceof Map) result.add((Map<?, ?>) p);
                }
            }
        } catch (Exception e) {
            com.codename1.io.Log.e(e);
        }
        return result;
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

    /** A JSON {@code false} (either form, see {@link #isTrue}); a missing value isn't false. */
    private static boolean isFalse(Object value) {
        return Boolean.FALSE.equals(value) || "false".equals(value);
    }

    /** Upper bound for a line's {@code "repeat"}, so a typo in the content can't flood the screen. */
    private static final int MAX_REPEAT = 10;

    /**
     * How many times to show a line: its {@code "repeat"} value (Codename One's JSONParser gives
     * numbers as Double, or as a String in some modes), else once.
     */
    private static int repeatCount(Object value) {
        int n = 1;
        if (value instanceof Number) {
            n = ((Number) value).intValue();
        } else if (value instanceof String) {
            try {
                n = (int) Double.parseDouble((String) value);
            } catch (NumberFormatException e) {
                n = 1;
            }
        }
        return Math.max(1, Math.min(MAX_REPEAT, n));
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

    /**
     * English instructions are drawn at this fraction of the Hebrew size, so they read as
     * secondary. Hebrew in {@code {braces}} (read but not said) is drawn at the same size.
     */
    private static final float INSTRUCTION_FONT_RATIO = 0.5f;
    /**
     * Hebrew in sections or lines marked {@code "smaller": true} (each Kaddish, Adonai sefatai
     * tiftach) is drawn at this fraction of the main Hebrew size.
     */
    private static final float SMALLER_FONT_RATIO = 0.85f;
    /**
     * Smallest size for English instructions. Kept separate from {@link #MIN_FONT} (the Hebrew
     * minimum): at typical Hebrew sizes the ratio gives less than MIN_FONT, so using it here
     * pinned the English at MIN_FONT and changes to the ratio had no effect.
     */
    private static final int MIN_INSTRUCTION_FONT = 8;

    /** The English size for Hebrew size {@code size} (see {@link #INSTRUCTION_FONT_RATIO}). */
    private static int englishSize(int size) {
        return Math.max(MIN_INSTRUCTION_FONT, Math.round(size * INSTRUCTION_FONT_RATIO));
    }

    /**
     * English instructions, always shown. Text is drawn smaller than the Hebrew (see
     * {@link #INSTRUCTION_FONT_RATIO}) and scales with it when the user pinches.
     */
    private final class InstructionText extends SpanLabel implements Resizable {
        private int appliedSize;

        InstructionText(String text) {
            super(text);
            getTextAllStyles().setAlignment(Component.LEFT);
            applyFontSize(fontSize);
        }

        /** Adds another instruction to this block, on its own line. */
        void append(String text) {
            setText(getText() + "\n" + text);
            rewrap(this);
        }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = englishFont();
            if (font == null) return;
            getTextAllStyles().setFont(font.derive(englishSize(size), Font.STYLE_PLAIN));
            rewrap(this);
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

    /**
     * Instructions starting with one of these words (any case) say who recites the next part, e.g.
     * "Hazzan", "Cong.", "Hazzan calls: Kohanim". They get their own bold label rather than joining an instruction block.
     */
    private static final String[] SPEAKER_CUES = {"hazzan", "cong.", "congregation"};

    private static boolean isSpeakerCue(String text) {
        String t = text.trim().toLowerCase();
        for (String cue : SPEAKER_CUES) {
            // Whole word only, so e.g. "Hazzanut ..." isn't taken for a cue.
            if (t.startsWith(cue) && (t.length() == cue.length() || !Character.isLetter(t.charAt(cue.length())))) {
                return true;
            }
        }
        return false;
    }

    /** A speaker cue ("Hazzan", "Cong.") shown as plain English text, sized like the instructions. */
    private final class SpeakerLabel extends SpanLabel implements Resizable {
        private int appliedSize;

        SpeakerLabel(String text) {
            super(text);
            getTextAllStyles().setAlignment(Component.LEFT);
            applyFontSize(fontSize);
        }

        @Override
        public int appliedSize() { return appliedSize; }

        @Override
        public void applyFontSize(int size) {
            appliedSize = size;
            Font font = englishFont();
            if (font == null) return;
            getTextAllStyles().setFont(font.derive(englishSize(size), Font.STYLE_BOLD));
            rewrap(this);
            repaint();
        }
    }
}
