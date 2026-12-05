import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Attributes;
import java.lang.classfile.Signature;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Modifier;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 校验直接 Compose / Workshop API / Skia ABI、精简 JRE 约束及集中符号表的反射/Hook 契约，不加载或执行宿主代码。
 * 用法：java scripts/VerifyComposeAbi.java <spmod路径> <SPW宿主归档路径>
 */
public class VerifyComposeAbi {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: java scripts/VerifyComposeAbi.java <spmod-path> <spw-host-archive-path>");
            System.exit(2);
        }

        Path spmod = Path.of(args[0]);
        Path spwHostArchive = Path.of(args[1]);

        Map<String, Set<String>> spwMethods = new HashMap<>();
        try (ZipFile zf = new ZipFile(spwHostArchive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || !isCheckedOwner(name)) continue;
                ClassModel cm = ClassFile.of().parse(zf.getInputStream(entry).readAllBytes());
                String owner = cm.thisClass().asInternalName();
                Set<String> methods = spwMethods.computeIfAbsent(owner, k -> new HashSet<>());
                for (MethodModel mm : cm.methods()) {
                    methods.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
        }

        if (spwMethods.isEmpty()) {
            System.err.println("ERROR: No androidx/compose classes found in " + spwHostArchive);
            System.exit(2);
        }

        int missing = 0;
        int forbidden = 0;

        try (ZipFile zf = new ZipFile(spmod.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || !name.startsWith("classes/com/spw/ai/assistant/")) continue;
                ClassModel cm = ClassFile.of().parse(zf.getInputStream(entry).readAllBytes());
                String caller = cm.thisClass().asInternalName();

                for (MethodModel mm : cm.methods()) {
                    if (mm.code().isEmpty()) continue;
                    for (CodeElement ce : mm.code().get()) {
                        if (!(ce instanceof InvokeInstruction ii)) continue;
                        String owner = ii.owner().asInternalName();

                        if (owner.startsWith("com/sun/net/httpserver/")) {
                            System.out.println("FORBIDDEN JRE API (not in SPW jlink): " + owner + " (called from " + caller + ")");
                            forbidden++;
                            continue;
                        }

                        if (!isCheckedOwner(owner)) continue;
                        String sig = ii.name().stringValue() + ii.type().stringValue();
                        Set<String> hostSet = spwMethods.get(owner);
                        if (hostSet == null) {
                            System.out.println("MISSING CLASS: " + owner + " (called from " + caller + ")");
                            missing++;
                        } else if (!hostSet.contains(sig)) {
                            if (!sig.startsWith("toString(") && !sig.startsWith("equals(") && !sig.startsWith("hashCode(")) {
                                System.out.println("MISSING METHOD: " + owner + "." + sig + " (called from " + caller + ")");
                                missing++;
                            }
                        }
                    }
                }
            }
        }

        System.out.println("INDEXED HOST COMPOSE/API/SKIA CLASSES: " + spwMethods.size());
        System.out.println("TOTAL FORBIDDEN JRE CALLS: " + forbidden);
        System.out.println("TOTAL MISSING: " + missing);

        int hostFailures;
        try (ZipFile plugin = new ZipFile(spmod.toFile()); ZipFile host = new ZipFile(spwHostArchive.toFile())) {
            var entry = plugin.getEntry("classes/com/spw/ai/assistant/SpwHostSymbols.class");
            if (entry == null) throw new IllegalArgumentException("Plugin is missing SpwHostSymbols.class");
            var symbols = new HashMap<String, String>();
            var model = ClassFile.of().parse(plugin.getInputStream(entry).readAllBytes());
            for (var field : model.fields()) {
                var value = field.findAttribute(Attributes.constantValue());
                if (value.isPresent() && value.get().constant() instanceof StringEntry s) {
                    symbols.put(field.fieldName().stringValue(), s.stringValue());
                }
            }
            hostFailures = new HostChecks(host, symbols).verify();
        }

        if (missing > 0 || forbidden > 0 || hostFailures > 0) {
            System.exit(1);
        }
    }

    static boolean isCheckedOwner(String owner) {
        return owner.startsWith("androidx/compose/") || owner.startsWith("com/xuncorp/spw/workshop/api/")
            || owner.startsWith("org/jetbrains/skia/");
    }

    // 契约使用产物中的符号值，避免检验源码映射却发布另一份旧产物。
    static final class HostChecks {
        private final ZipFile host;
        private final Map<String, String> symbols;
        private final Map<String, ClassModel> classes = new HashMap<>();
        private final Set<String> checked = new HashSet<>();
        private final Map<String, int[]> counts = new LinkedHashMap<>();
        private String group = "classes";
        int failures;

        HostChecks(ZipFile host, Map<String, String> symbols) {
            this.host = host;
            this.symbols = symbols;
        }

        String symbol(String key) {
            checked.add(key);
            String value = symbols.get(key);
            if (value == null) throw new IllegalArgumentException("Missing symbol contract key: " + key);
            return value;
        }

        String owner(String key) { return symbol(key).replace('.', '/'); }
        String type(String key) { return "L" + owner(key) + ";"; }
        int[] count() { return counts.computeIfAbsent(group, k -> new int[3]); }
        void fail(String detail) {
            failures++;
            count()[1]++;
            System.out.println("[HOST/" + group + "] " + detail);
        }

        ClassModel load(String name) throws IOException {
            if (name == null) return null;
            if (!classes.containsKey(name)) {
                var entry = host.getEntry(name + ".class");
                classes.put(name, entry == null ? null : ClassFile.of().parse(host.getInputStream(entry).readAllBytes()));
            }
            return classes.get(name);
        }

        // getMethod 可访问继承的公开成员；构造器与已知单例字段只查当前类。
        List<MethodModel> methods(String name) throws IOException {
            var result = new ArrayList<MethodModel>();
            collectMethods(name, result, new HashSet<>());
            return result;
        }

        void collectMethods(String name, List<MethodModel> result, Set<String> seen) throws IOException {
            if (name == null || !seen.add(name)) return;
            var cls = load(name);
            if (cls == null) return;
            result.addAll(cls.methods());
            if (cls.superclass().isPresent()) collectMethods(cls.superclass().get().asInternalName(), result, seen);
            for (var it : cls.interfaces()) collectMethods(it.asInternalName(), result, seen);
        }

        MethodModel method(String cls, String name, String descriptor, boolean requireStatic, boolean allowNonPublic) throws IOException {
            count()[0]++;
            if (cls == null || load(cls) == null) { count()[2]++; return null; }
            var candidates = allowNonPublic || name.equals("<init>") ? load(cls).methods() : methods(cls);
            for (var m : candidates) {
                int flags = m.flags().flagsMask();
                if (m.methodName().equalsString(name) && m.methodType().equalsString(descriptor)
                    && (!requireStatic || Modifier.isStatic(flags)) && (allowNonPublic || Modifier.isPublic(flags))) return m;
            }
            fail("MISSING METHOD: " + cls + "." + name + descriptor + (requireStatic ? " static required" : ""));
            return null;
        }

        MethodModel mapped(String cls, String key, String descriptor, boolean requireStatic) throws IOException {
            return method(cls, symbol(key), descriptor, requireStatic, false);
        }

        String field(String cls, String key, String expectedType) throws IOException {
            String name = symbol(key);
            count()[0]++;
            if (cls == null || load(cls) == null) { count()[2]++; return null; }
            for (var f : load(cls).fields()) {
                String desc = f.fieldType().stringValue();
                if (f.fieldName().equalsString(name) && Modifier.isPublic(f.flags().flagsMask())
                    && Modifier.isStatic(f.flags().flagsMask()) && desc.startsWith("L")
                    && (expectedType == null || desc.equals(expectedType))) return desc.substring(1, desc.length() - 1);
            }
            fail("MISSING STATIC FIELD: " + cls + "." + name + " " + expectedType);
            return null;
        }

        void instanceField(String cls, String key, String expectedType) throws IOException {
            String name = symbol(key);
            count()[0]++;
            if (cls == null || load(cls) == null) { count()[2]++; return; }
            for (var f : load(cls).fields()) {
                if (f.fieldName().equalsString(name) && f.fieldType().equalsString(expectedType)
                    && !Modifier.isStatic(f.flags().flagsMask())) return;
            }
            fail("MISSING INSTANCE FIELD: " + cls + "." + name + " " + expectedType);
        }

        String returnedOwner(String cls, String key, String parameters, boolean requireStatic) throws IOException {
            String name = symbol(key);
            count()[0]++;
            if (cls == null || load(cls) == null) { count()[2]++; return null; }
            var matches = methods(cls).stream().filter(m -> m.methodName().equalsString(name)
                && m.methodType().stringValue().startsWith(parameters + "L")
                && Modifier.isPublic(m.flags().flagsMask()) && (!requireStatic || Modifier.isStatic(m.flags().flagsMask()))
                && !m.flags().has(java.lang.reflect.AccessFlag.BRIDGE)).toList();
            // 重写父方法不产生额外候选；返回类型有歧义时不任选一个。
            var descriptors = matches.stream().map(m -> m.methodType().stringValue()).distinct().toList();
            if (descriptors.size() == 1) {
                String desc = descriptors.getFirst();
                return desc.substring(parameters.length() + 1, desc.length() - 1);
            }
            fail("MISSING/AMBIGUOUS RETURN: " + cls + "." + name + parameters);
            return null;
        }

        String typeArgument(MethodModel method) {
            if (method != null && method.findAttribute(Attributes.signature()).isPresent()) {
                var result = method.findAttribute(Attributes.signature()).get().asMethodSignature().result();
                if (result instanceof Signature.ClassTypeSig cls && cls.typeArgs().size() == 1
                    && cls.typeArgs().getFirst() instanceof Signature.TypeArg.Bounded arg
                    && arg.boundType() instanceof Signature.ClassTypeSig bound) {
                    String desc = bound.classDesc().descriptorString();
                    return desc.substring(1, desc.length() - 1);
                }
            }
            fail("UNRESOLVED GENERIC TYPE: cannot validate dependent queue members");
            return null;
        }

        MethodModel composable(String cls, String key, String parameters) throws IOException {
            String name = symbol(key);
            count()[0]++;
            if (load(cls) == null) { count()[2]++; return null; }
            var matches = load(cls).methods().stream().filter(m -> {
                String desc = m.methodType().stringValue();
                int composer = desc.indexOf("Landroidx/compose/runtime/Composer;");
                return m.methodName().equalsString(name) && Modifier.isStatic(m.flags().flagsMask())
                    && composer >= 0 && (parameters == null || desc.substring(0, composer).equals("(" + parameters))
                    && desc.substring(composer + "Landroidx/compose/runtime/Composer;".length()).matches("I+\\)V");
            }).toList();
            if (matches.size() == 1) return matches.getFirst();
            fail("MISSING/AMBIGUOUS COMPOSABLE: " + cls + "." + name);
            return null;
        }

        void callsite(String caller, String targetOwner, MethodModel target) throws IOException {
            count()[0]++;
            if (load(caller) == null || target == null) { count()[2]++; return; }
            for (var m : load(caller).methods()) {
                if (m.code().isEmpty()) continue;
                for (var code : m.code().get()) {
                    if (code instanceof InvokeInstruction call && call.owner().asInternalName().equals(targetOwner)
                        && call.name().equalsString(target.methodName().stringValue())
                        && call.type().equalsString(target.methodType().stringValue())) return;
                }
            }
            fail("MISSING HOOK CALLSITE: " + caller + " -> " + targetOwner + "." + target.methodName());
        }

        int verify() throws IOException {
            for (String key : symbols.keySet().stream().filter(k -> k.endsWith("_CLASS")).sorted().toList()) {
                count()[0]++;
                if (load(owner(key)) == null) fail("MISSING CLASS: " + key + " = " + symbol(key));
            }
            String composer = "Landroidx/compose/runtime/Composer;";
            String continuation = "Lkotlin/coroutines/Continuation;";
            String list = "Ljava/util/List;", string = "Ljava/lang/String;", object = "Ljava/lang/Object;";

            group = "theme";
            String theme = owner("SALT_THEME_CLASS");
            field(theme, "SALT_THEME_INSTANCE", type("SALT_THEME_CLASS"));
            String colors = returnedOwner(theme, "SALT_THEME_COLORS_METHOD", "(" + composer + "I)", false);
            for (String part : List.of("HIGHLIGHT", "TEXT", "SUB_TEXT", "BACKGROUND", "SUB_BACKGROUND", "POPUP", "STROKE")) {
                mapped(colors, "SALT_COLORS_" + part + "_METHOD", "()J", false);
            }
            mapped(owner("MAIN_CONTENT_TINT_CLASS"), "MAIN_CONTENT_TINT_METHOD", "(" + composer + ")J", true);
            String styles = returnedOwner(theme, "SALT_THEME_TEXT_STYLES_METHOD", "(" + composer + "I)", false);
            mapped(styles, "SALT_TEXT_STYLE_MAIN_METHOD", "()Landroidx/compose/ui/text/TextStyle;", false);
            String defaults = owner("BASIC_SCREEN_DEFAULTS_CLASS");
            field(defaults, "BASIC_SCREEN_DEFAULTS_INSTANCE", type("BASIC_SCREEN_DEFAULTS_CLASS"));
            mapped(defaults, "BASIC_SCREEN_TITLE_BAR_HEIGHT_METHOD", "()F", false);
            mapped(defaults, "BASIC_SCREEN_CONTENT_PADDING_METHOD", "(" + composer + "I)Landroidx/compose/foundation/layout/PaddingValues;", false);

            group = "hooks";
            var appNav = composable(owner("APP_NAVIGATION_CLASS"), "APP_NAVIGATION_METHOD", null);
            callsite(owner("NAV_CONTENT_SINGLETON_CLASS"), owner("APP_NAVIGATION_CLASS"), appNav);
            var content = composable(owner("NAV_CONTENT_CLASS"), "NAV_CONTENT_METHOD",
                "Ldev/chrisbanes/haze/HazeState;Landroidx/compose/ui/Modifier;FF");
            callsite(owner("MAIN_SURFACE_CLASS"), owner("NAV_CONTENT_CLASS"), content);
            var sidebar = composable(owner("SIDEBAR_CLASS"), "SIDEBAR_METHOD",
                "Landroidx/compose/ui/Modifier;F" + type("SIDEBAR_VIEW_MODEL_CLASS"));
            callsite(owner("NAV_CONTENT_CLASS"), owner("SIDEBAR_CLASS"), sidebar);
            var sidebarRouteItem = composable(owner("SIDEBAR_CLASS"), "SIDEBAR_ROUTE_ITEM_METHOD",
                type("SIDEBAR_ROUTE_ITEM_CLASS"));
            mapped(owner("SIDEBAR_CLASS"), "SIDEBAR_ROUTE_ITEM_METHOD",
                "(" + type("SIDEBAR_ROUTE_ITEM_CLASS") + composer + "I)V", true);
            callsite(owner("SIDEBAR_ITEMS_CONTENT_CLASS"), owner("SIDEBAR_CLASS"), sidebarRouteItem);
            mapped(owner("SIDEBAR_ROUTE_ITEM_CLASS"), "SIDEBAR_ROUTE_GETTER", "()" + type("SCREEN_ROUTE_CLASS"), false);
            var caption = composable(owner("DEBUG_CAPTION_BUTTON_CLASS"), "DEBUG_CAPTION_BUTTON_METHOD", "");
            callsite(owner("CAPTION_BUTTONS_CLASS"), owner("DEBUG_CAPTION_BUTTON_CLASS"), caption);
            var shared = mapped(owner("SHARED_TRANSITION_SCOPE_CLASS"), "SHARED_TRANSITION_LAYOUT_METHOD",
                "(Landroidx/compose/ui/Modifier;Lkotlin/jvm/functions/Function3;" + composer + "II)V", true);
            callsite(owner("APP_NAVIGATION_CLASS"), owner("SHARED_TRANSITION_SCOPE_CLASS"), shared);
            mapped(owner("SIDEBAR_ITEM_LAYOUT_CLASS"), "SIDEBAR_ITEM_STYLE_LOCAL_GETTER",
                "()Landroidx/compose/runtime/ProvidableCompositionLocal;", true);
            String style = owner("SIDEBAR_ITEM_STYLE_CLASS");
            mapped(style, "SIDEBAR_STYLE_BG_METHOD", "(ZZ)J", false);
            mapped(style, "SIDEBAR_STYLE_TEXT_COLOR_METHOD", "(Z)J", false);
            mapped(style, "SIDEBAR_STYLE_TEXT_STYLE_METHOD", "(Z)Landroidx/compose/ui/text/TextStyle;", false);
            mapped(style, "SIDEBAR_STYLE_INDICATOR_METHOD", "()Z", false);

            group = "navigation/config";
            String navigator = owner("NAVIGATOR_CLASS");
            method(owner("APP_NAVIGATION_CLASS"), "getLocalNavigator", "()Landroidx/compose/runtime/ProvidableCompositionLocal;", true, false);
            method(navigator, "getNavBackStack", "()Landroidx/navigation3/runtime/NavBackStack;", false, false);
            for (String name : List.of("navigate", "replace")) {
                method(navigator, name, "(" + type("SCREEN_ROUTE_CLASS") + ")V", false, false);
            }
            for (String name : List.of("back", "forward")) method(navigator, name, "()V", false, false);
            method(owner("MOD_CONFIG_ROUTE_CLASS"), "<init>", "(" + string + ")V", false, false);
            String config = owner("APP_CONFIG_CLASS");
            method(config, "getSpwWindowStyle", "()Lcom/xuncorp/voxzen/ui/theme/SpwWindowStyle;", false, false);
            method(config, "getLightDarkTheme", "()Lcom/xuncorp/voxzen/ui/theme/LightDarkTheme;", false, false);
            method(config, "getWallpaperFilePath", "()" + string, false, false);

            group = "queue";
            String controller = owner("PLAYBACK_CONTROLLER_CLASS");
            var stateFlow = method(controller, "getPlaybackQueueState", "()" + type("STATE_FLOW_CLASS"), false, false);
            String state = typeArgument(stateFlow);
            mapped(state, "PLAYBACK_QUEUE_STATE_MODE_METHOD", "()" + type("PLAYBACK_MODE_CLASS"), false);
            var normalList = mapped(state, "PLAYBACK_QUEUE_STATE_NORMAL_LIST_METHOD", "()" + list, false);
            mapped(state, "PLAYBACK_QUEUE_STATE_SHUFFLE_LIST_METHOD", "()" + list, false);
            mapped(state, "PLAYBACK_QUEUE_STATE_NORMAL_INDEX_METHOD", "()I", false);
            mapped(state, "PLAYBACK_QUEUE_STATE_SHUFFLE_INDEX_METHOD", "()I", false);
            String item = type("PISCES_MEDIA_ITEM_CLASS");
            String wrapper = typeArgument(normalList);
            if (!owner("PISCES_MEDIA_ITEM_CLASS").equals(wrapper)) {
                mapped(wrapper, "PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER", "()" + object, false);
            } else { symbol("PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER"); }
            for (String part : List.of("ID", "TITLE", "ARTIST", "ALBUM", "ALBUM_ARTIST", "PATH")) {
                mapped(owner("PISCES_MEDIA_ITEM_CLASS"), "PISCES_ITEM_" + part + "_METHOD", "()" + string, false);
            }
            method(owner("PISCES_MEDIA_ITEM_CLASS"), "<init>", "(" + string.repeat(6) + ")V", false, false);
            method(controller, "addToPlayNext", "(" + type("PLAYBACK_QUEUE_INSERT_MODE_CLASS") + "[" + item + ")V", false, false);
            method(controller, "changePlaybackMode", "(" + type("PLAYBACK_MODE_CLASS") + ")V", false, false);
            method(controller, "setPlaybackQueue", "(" + list + "I)V", false, false);
            for (String name : List.of("prepare", "play", "pause", "playOrPause", "next", "previous", "stop", "clearPlaybackQueue")) {
                method(controller, name, "()V", false, false);
            }

            method(controller, "seekTo", "(J)V", false, false);
            method(controller, "changeVolume", "(F)V", false, false);
            method(controller, "changeSpeed", "(F)V", false, false);
            method(controller, "removeMediaItems", "([" + item + ")V", false, false);
            method(controller, "moveMediaItem", "(II)V", false, false);
            method(controller, "playMusicAt", "(IZ)V", false, false);
            method(controller, "getPlayerState", "()" + type("PISCES_PLAYER_STATE_CLASS"), false, false);
            method(controller, "getPlaybackSpeed", "()F", false, false);

            group = "lyrics/devices/diagnostics";
            mapped(owner("PLAYBACK_MONITOR_CLASS"), "PLAYBACK_LYRICS_TIME_METHOD", "()" + type("STATE_FLOW_CLASS"), false);
            var deviceList = mapped(controller, "PLAYBACK_DEVICE_LIST_METHOD", "()" + list, false);
            if (!owner("PISCES_DEVICE_CLASS").equals(typeArgument(deviceList))) fail("Unexpected output device type");
            mapped(controller, "PLAYBACK_DEVICE_ID_METHOD", "()" + string, false);
            mapped(controller, "PLAYBACK_CHANGE_DEVICE_METHOD", "(" + string + ")V", false);
            mapped(owner("APP_CONFIG_CLASS"), "APP_CONFIG_DEVICE_SETTER", "(" + string + ")V", false);
            String device = owner("PISCES_DEVICE_CLASS");
            for (String part : List.of("ID", "NAME", "DISPLAY")) mapped(device, "PISCES_DEVICE_" + part + "_METHOD", "()" + string, false);
            for (String part : List.of("ENABLED", "INPUT")) mapped(device, "PISCES_DEVICE_" + part + "_METHOD", "()Z", false);
            mapped(device, "PISCES_DEVICE_DEFAULT_METHOD", "()" + type("PISCES_DEVICE_CLASS"), true);
            method(device, "<init>", "(" + string.repeat(3) + "ZZZI)V", false, false);
            String playbackService = returnedOwner(controller, "PLAYBACK_SERVICE_GETTER", "()", false);
            mapped(playbackService, "PLAYBACK_PLAYER_GETTER", "()" + type("PISCES_PLAYER_CLASS"), false);
            String player = owner("PISCES_PLAYER_CLASS");
            returnedOwner(player, "PISCES_PLAYER_MODE_METHOD", "()", false);
            mapped(player, "PISCES_PLAYER_VOLUME_METHOD", "()F", false);
            String playbackError = returnedOwner(player, "PISCES_PLAYER_ERROR_METHOD", "()", false);
            returnedOwner(playbackError, "PISCES_ERROR_CODE_METHOD", "()", false);
            mapped(controller, "PLAYBACK_INFO_METHOD", "()" + type("PISCES_INFO_CLASS"), false);
            String info = owner("PISCES_INFO_CLASS");
            mapped(info, "PISCES_INFO_RATE_METHOD", "()I", false);
            mapped(info, "PISCES_INFO_CHANNELS_METHOD", "()I", false);
            instanceField(info, "PISCES_INFO_BITS_FIELD", type("PISCES_BITS_CLASS"));
            method(info, "<init>", "(III" + type("PISCES_BITS_CLASS") + ")V", false, false);

            group = "database/playlists";
            String holder = owner("APP_DATABASE_HOLDER_CLASS");
            field(holder, "APP_DATABASE_HOLDER_INSTANCE", type("APP_DATABASE_HOLDER_CLASS"));
            String db = returnedOwner(holder, "APP_DATABASE_GETTER", "()", false);
            String trackDao = returnedOwner(db, "APP_DATABASE_TRACK_DAO_METHOD", "()", false);
            String playlistDao = returnedOwner(db, "APP_DATABASE_PLAYLIST_DAO_METHOD", "()", false);
            mapped(trackDao, "TRACK_DAO_ALL_METHOD", "(" + continuation + ")" + object, false);
            mapped(playlistDao, "PLAYLIST_DAO_FIND_BY_ID_METHOD", "(" + string + continuation + ")" + object, false);
            String repo = owner("PLAYLIST_REPO_CLASS");
            String companion = field(repo, "PLAYLIST_REPO_COMPANION_FIELD", null);
            mapped(companion, "PLAYLIST_REPO_INSTANCE_METHOD", "()" + type("PLAYLIST_REPO_CLASS"), false);
            mapped(repo, "PLAYLIST_REPO_ADD_TRACKS_METHOD", "(" + list + type("PLAYLIST_ENTITY_CLASS") + continuation + ")" + object, false);
            mapped(repo, "PLAYLIST_REPO_REMOVE_TRACKS_METHOD", "(" + list + string + continuation + ")" + object, false);
            mapped(repo, "PLAYLIST_REPO_UPDATE_METHOD", "(" + type("PLAYLIST_UPDATE_CLASS") + continuation + ")" + object, false);
            mapped(repo, "PLAYLIST_REPO_SORT_METHOD", "(" + string + type("PLAYLIST_SORT_CLASS") + continuation + ")" + object, false);
            mapped(repo, "PLAYLIST_REPO_SORT_DESC_METHOD", "(" + string + "Z" + continuation + ")" + object, false);
            method(owner("PLAYLIST_SORT_CLASS"), "valueOf", "(" + string + ")" + type("PLAYLIST_SORT_CLASS"), true, false);
            mapped(owner("PLAYLIST_ENTITY_CLASS"), "PLAYLIST_SORT_GETTER", "()I", false);
            mapped(owner("PLAYLIST_ENTITY_CLASS"), "PLAYLIST_SORT_DESC_GETTER", "()Z", false);
            method(owner("PLAYLIST_REPO_CREATE_BLOCK_CLASS"), "<init>", "(" + type("PLAYLIST_REPO_CLASS") + string.repeat(2) + list + continuation + ")V", false, true);
            method(owner("PLAYLIST_REPO_DELETE_BLOCK_CLASS"), "<init>", "(" + type("PLAYLIST_REPO_CLASS") + type("PLAYLIST_ENTITY_CLASS") + continuation + ")V", false, true);
            method(owner("PLAYLIST_UPDATE_CLASS"), "<init>", "(" + string.repeat(3) + ")V", false, false);
            method(owner("REPO_REMOVE_TRACKS_BLOCK_CLASS"), "<init>", "(Z[" + type("TRACK_ENTITY_CLASS") + continuation + ")V", false, true);
            method(owner("REPO_REMOVE_TRACKS_BLOCK_CLASS"), "invoke", "(" + object.repeat(2) + ")" + object, false, false);
            mapped(owner("ROOM_DB_UTIL_CLASS"), "ROOM_PERFORM_SUSPENDING_METHOD", "(" + type("ROOM_DATABASE_CLASS") + "ZZLkotlin/jvm/functions/Function1;" + continuation + ")" + object, true);
            method(owner("SQLITE_CONNECTION_CLASS"), "prepare", "(" + string + ")" + type("SQLITE_STATEMENT_CLASS"), false, false);
            method(owner("SQLITE_STATEMENT_CLASS"), "close", "()V", false, false);
            method(owner("TRACK_ENTITY_CLASS"), "<init>", "(" + string.repeat(6) + "IIZII" + string + "ZJJJIJIIF" + type("TRACK_REPLAY_GAIN_CLASS") + string + ")V", false, false);

            group = "folders";
            String vri = owner("VRI_CLASS");
            String vriCompanion = field(vri, "VRI_COMPANION_FIELD", null);
            mapped(vriCompanion, "VRI_FROM_PATH_METHOD", "(" + string + ")" + type("VRI_CLASS"), false);
            mapped(vri, "VRI_VALUE_METHOD", "()" + string, false);
            method(owner("FOLDER_ENTITY_CLASS"), "<init>", "(" + string + "JZ" + string + ")V", false, false);
            if (db != null) method(owner("FOLDER_REPO_CLASS"), "<init>", "(L" + db + ";)V", false, false);
            mapped(owner("FOLDER_REPO_CLASS"), "FOLDER_REPO_ADD_METHOD", "(" + type("FOLDER_ENTITY_CLASS") + continuation + ")" + object, false);
            field(owner("LIBRARY_SCANNER_CLASS"), "LIBRARY_SCANNER_INSTANCE_FIELD", type("LIBRARY_SCANNER_CLASS"));
            mapped(owner("LIBRARY_SCANNER_CLASS"), "LIBRARY_SCANNER_SCAN_METHOD", "()V", false);
            String service = owner("REPO_SERVICE_CLASS");
            mapped(service, "REPO_REMOVE_FOLDER_METHOD", "(" + type("FOLDER_ENTITY_CLASS") + "ZZ" + continuation + ")" + object, false);
            mapped(service, "REPO_REBUILD_LIBRARY_METHOD", "()V", false);
            mapped(service, "REPO_REREAD_TRACKS_METHOD", "(" + list + continuation + ")" + object, false);
            mapped(service, "REPO_SCAN_TRACKS_METHOD", "(" + list + continuation + ")" + object, false);

            group = "metadata";
            String genres = owner("GENRE_CATALOG_CLASS");
            mapped(genres, "GENRE_VALUES_METHOD", "()[" + type("GENRE_CATALOG_CLASS"), true);
            mapped(genres, "GENRE_TAGS_METHOD", "()" + list, false);
            String audioIo = owner("TAG_AUDIO_IO_CLASS");
            String audioFile = owner("TAG_AUDIO_FILE_CLASS");
            String tag = owner("TAG_CLASS");
            String fieldKey = owner("TAG_FIELD_KEY_CLASS");
            mapped(audioIo, "TAG_READ_METHOD", "(Ljava/io/File;)" + type("TAG_AUDIO_FILE_CLASS"), true);
            mapped(audioFile, "TAG_GET_METHOD", "()" + type("TAG_CLASS"), false);
            mapped(audioFile, "TAG_CREATE_METHOD", "()" + type("TAG_CLASS"), false);
            mapped(audioFile, "TAG_COMMIT_METHOD", "()V", false);
            mapped(tag, "TAG_ALL_METHOD", "(" + type("TAG_FIELD_KEY_CLASS") + ")" + list, false);
            mapped(tag, "TAG_SET_METHOD", "(" + type("TAG_FIELD_KEY_CLASS") + "[" + string + ")V", false);
            mapped(tag, "TAG_DELETE_METHOD", "(" + type("TAG_FIELD_KEY_CLASS") + ")V", false);
            String artwork = owner("TAG_ARTWORK_CLASS");
            method(owner("TAG_STANDARD_ARTWORK_CLASS"), "<init>", "()V", false, false);
            mapped(tag, "TAG_ARTWORK_LIST_METHOD", "()" + list, false);
            mapped(tag, "TAG_ARTWORK_DELETE_METHOD", "()V", false);
            mapped(tag, "TAG_SET_METHOD", "(" + type("TAG_ARTWORK_CLASS") + ")V", false);
            mapped(artwork, "TAG_ARTWORK_DATA_METHOD", "()[B", false);
            mapped(artwork, "TAG_ARTWORK_DATA_SETTER", "([B)V", false);
            mapped(artwork, "TAG_ARTWORK_MIME_SETTER", "(" + string + ")V", false);
            mapped(artwork, "TAG_ARTWORK_TYPE_SETTER", "(I)V", false);
            for (String key : List.of("TAG_FIELD_TITLE", "TAG_FIELD_ARTIST", "TAG_FIELD_ALBUM", "TAG_FIELD_ALBUM_ARTIST",
                    "TAG_FIELD_GENRE", "TAG_FIELD_YEAR", "TAG_FIELD_TRACK", "TAG_FIELD_TRACK_TOTAL", "TAG_FIELD_DISC",
                    "TAG_FIELD_DISC_TOTAL", "TAG_FIELD_COMMENT")) field(fieldKey, key, type("TAG_FIELD_KEY_CLASS"));

            group = "coverage";
            for (String key : symbols.keySet().stream().sorted().toList()) {
                if (!checked.contains(key)) fail("UNCHECKED SYMBOL: " + key);
            }
            counts.forEach((name, c) -> System.out.println("HOST CONTRACT " + name + ": checks=" + c[0] + " failed=" + c[1] + " skipped=" + c[2]));
            System.out.println("TOTAL HOST SYMBOL FAILURES: " + failures);
            return failures;
        }
    }
}
