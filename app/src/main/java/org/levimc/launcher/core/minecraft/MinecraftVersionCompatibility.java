package org.levimc.launcher.core.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Central Minecraft Bedrock version handling.
 *
 * Bedrock used 1.21.x numbering and later moved to 26.x. Internally both are
 * normalized to the same comparable form: 26.60.3 -> 1.26.60.3.
 */
public final class MinecraftVersionCompatibility {
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("(?<!\\d)(\\d+(?:\\.\\d+){1,4})(?!\\d)");

    private static volatile String currentVersion = "";

    private MinecraftVersionCompatibility() {
    }

    public static void setCurrentVersion(String version) {
        currentVersion = version == null ? "" : version.trim();
    }

    public static String getCurrentVersion() {
        return currentVersion;
    }

    /**
     * Unknown version strings are allowed through, matching the launcher's
     * previous fail-open behavior. Recognized versions outside the range are
     * rejected.
     */
    public static boolean isSupportedVersion(String version) {
        int[] parts = parseNormalized(version);
        if (parts == null || parts.length < 2) {
            return true;
        }
        if (parts[0] != 1 || parts[1] < 21 || parts[1] > 26) {
            return false;
        }
        // Keep the launcher's pre-existing 1.21.80 minimum: older 1.21 builds
        // were explicitly rejected and their runtime layout is not verified here.
        return parts[1] > 21 || compare(parts, new int[]{1, 21, 80}) >= 0;
    }

    public static boolean isAtLeast(String version, String targetVersion) {
        int[] current = parseNormalized(version);
        int[] target = parseNormalized(targetVersion);
        if (current == null || target == null) {
            return false;
        }
        return compare(current, target) >= 0;
    }

    public static int compareVersions(String left, String right) {
        int[] leftParts = parseNormalized(left);
        int[] rightParts = parseNormalized(right);
        if (leftParts == null || rightParts == null) {
            throw new IllegalArgumentException("Unrecognized Minecraft version");
        }
        return compare(leftParts, rightParts);
    }

    /**
     * The original CameraAPI and VanillaCameraAPI vtable-slot hooks in this
     * project were written for the 1.26.52 family only. Newer builds (1.21.80)
     * use separate, byte-verified profiles below; keep this legacy gate for the
     * 1.26.52 family.
     */
    public static boolean hasCameraApiVtableProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 26 && parts[2] == 52
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasCurrentCameraApiVtableProfile() {
        return hasCameraApiVtableProfile(currentVersion);
    }

    /**
     * The 1.21.80 zoom profile hooks {@code CameraAPI::tryGetFOV} at vtable slot 6
     * (thunk entry RVA 0x4bad51c). The 1.21.80 thunk converts the camera FOV from
     * degrees to radians and returns it as {@code std::optional<float>} packed in
     * x0, unlike the legacy 1.26.52 slot 7 Q32.32 layout. The 32-byte entry prefix
     * was verified against 1.21.80 only, so this profile must fail closed elsewhere.
     */
    public static boolean hasCameraFovProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasCameraFovProfile() {
        return hasCameraFovProfile(currentVersion);
    }

    /**
     * Zoom: verified 1.21.80 tryGetFOV profile, the legacy 1.26.52 family, and the 1.26.60
     * option profile (writes the {@code gfx_field_of_view} OptionFloat object located by its
     * verified vtable base+0x13B56C68; native fails closed if the object is not found).
     */
    public static boolean hasZoomProfile(String version) {
        return hasCameraFovProfile(version) || hasCameraApiVtableProfile(version)
                || is12660ProfileVersion(version);
    }

    public static boolean hasZoomProfile() {
        return hasZoomProfile(currentVersion);
    }

    /**
     * Freelook hooks {@code CameraClientInstance} vtable slot 7 (RVA 0x4cadafc)
     * and adds orbit offsets to the rotation returned to the renderer. The slot,
     * full 48-byte entry pattern and rotation layout were verified against
     * 1.21.80 only, so the module fails closed on every other version.
     */
    public static boolean hasFreelookProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasFreelookProfile() {
        return hasFreelookProfile(currentVersion);
    }

    /**
     * Snaplook uses the same {@code VanillaCameraAPI} perspective getter hook as the
     * Quick Perspective button: the verified 1.21.80 profile plus the legacy 1.26.52
     * family. The 1.21.80 slot 7 thunk is byte-verified in native code.
     */
    public static boolean hasSnaplookProfile(String version) {
        return hasCameraPerspectiveProfile(version) || hasCameraApiVtableProfile(version);
    }

    public static boolean hasSnaplookProfile() {
        return hasSnaplookProfile(currentVersion);
    }

    /**
     * The armor durability HUD hooks {@code HudArmorRenderer::update} (vtable slot 4) and reads
     * the armor stacks through the equipment accessor plus the stack damage getter and
     * {@code Item::getMaxDamage}. Profiles exist for 1.21.80 (signature scan, getMaxDamage slot
     * 36) and 1.26.60 (base-relative RVAs from update, getMaxDamage slot 37, 0x20 damage field);
     * native verifies every entry byte, picks the first fully matching profile and fails closed
     * everywhere else.
     */
    public static boolean hasArmorDurabilityProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && (parts[1] == 21 && parts[2] == 80
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasArmorDurabilityProfile() {
        return hasArmorDurabilityProfile(currentVersion);
    }

    /**
     * The potion HUD hooks {@code HudMobEffectsRenderer::render} (vtable slot 17) and reads the
     * effect vector, effect definitions and display gate through byte-verified helper bodies.
     * Profiles exist for 1.21.80 (helper signatures, 0x80-byte slots) and 1.26.60 (RVA table
     * 0x141d8908, 0xa0-byte slots, helpers verified by full entry bytes); native picks the
     * first fully matching profile and fails closed everywhere else.
     */
    public static boolean hasPotionHudProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && (parts[1] == 21 && parts[2] == 80
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasPotionHudProfile() {
        return hasPotionHudProfile(currentVersion);
    }

    /**
     * Fullbright: on 1.21.80 it hooks the lightmap pixel writers of the Base/Overworld/Nether/End
     * {@code LightTextureImageBuilder} vtables and patches the 16x16 RGBA buffer at image+0x18;
     * on 1.26.60 it locates the {@code gfx_gamma} OptionFloat object (vtable base+0x13B56C68)
     * and writes its value fields directly. Native verifies the option vtable/constructor entry
     * bytes and fails closed everywhere else.
     */
    public static boolean hasFullbrightProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasFullbrightProfile() {
        return hasFullbrightProfile(currentVersion);
    }

    /**
     * Auto Totem hooks {@code LocalPlayer::tick} (vtable slot 224) and sends a vanilla
     * ItemStackRequestActionSwap through byte-verified 1.21.80 helpers. The vtable slot,
     * helper bodies and slot/item offsets were verified against 1.21.80 only, so the native
     * module must stay off everywhere else and fail closed instead of guessing.
     */
    public static boolean hasAutoTotemProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasAutoTotemProfile() {
        return hasAutoTotemProfile(currentVersion);
    }

    /**
     * NoRender hooks the fog render pass and the effect queries
     * {@code Mob::hasEffect} / {@code Mob::getEffect}; ids 9/15/30 answer "no effect"
     * while enabled. On 1.21.80: fog RVA 0x7459ea4, hasEffect 0xaf65ca4, getEffect
     * 0xaf65d1c (MobEffect* id at +8). On 1.26.60: fog SetupFogPlayer RVA 0xb7bf714
     * (LevelRendererPlayer vtable slot 20), hasEffect 0xfd98d48, getEffect 0xfdad7e8
     * (int id), plus the render passes particles 0xb05e91c, clouds 0xb7f6414, fire
     * 0xab4e9f4, weather 0xb767fb0 and overlay 0xb7fef24. The addresses and the full
     * entry prefixes were verified against those two builds only, so the native module
     * must stay off everywhere else and fail closed instead of guessing.
     */
    public static boolean hasNoRenderProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasNoRenderProfile() {
        return hasNoRenderProfile(currentVersion);
    }

    /**
     * ESP reads the projected tag rectangle, the formatted name, the actor and the armor via
     * ActorEquipmentComponent::getItem. On 1.21.80 it hooks HudNameTagRenderer::render (slot 17,
     * name at renderer+0x10, getItem signature, plus the x-ray material-state hooks). On 1.26.60
     * it hooks the renderer (name at renderer+0x28, no out-buffer argument) and the nametag
     * background helper (RVA 0x99d2968, caller 0x9a289d4) and reads armor through RVA 0xfd9bda0;
     * the x-ray hooks stay 1.21.80-only. Native verifies every entry byte and fails closed.
     */
    public static boolean hasEspProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasEspProfile() {
        return hasEspProfile(currentVersion);
    }

    /**
     * True for the 1.26.60 family (26.60.x normalizes to 1.26.60.x). Native
     * profiles for this family are selected by full entry-byte verification and
     * fail closed when any byte differs.
     */
    public static boolean is12660ProfileVersion(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 26 && parts[2] == 60
                && (parts.length < 4 || parts[3] <= 99);
    }

    /**
     * DeathPoint hooks LocalPlayer::tick (vtable slot 25, RVA 0x6540bf4) and
     * LocalPlayer::handleActorEvent (slot 70, RVA 0x654a460) and reads the
     * position getter (slot 12, RVA 0xaf67aa8) plus the head rotation reader
     * (RVA 0xaf86004) on 1.21.80. On 1.26.60 getPosition moved to slot 13
     * (RVA 0xfd8e62c), tick is 0xaf5e460, handleActorEvent is 0x1020b574 and
     * the head rotation reader is 0xfdafbbc. Native verifies every entry byte
     * and fails closed when anything differs.
     */
    public static boolean hasDeathPointProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || (parts[1] == 26 && parts[2] == 60))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasDeathPointProfile() {
        return hasDeathPointProfile(currentVersion);
    }

    /**
     * View Model hooks the first-person renderer, the hand renderer and the item renderer and
     * transforms the top matrix-stack entry for the duration of the vanilla call. 1.21.80:
     * renderFirstPerson 0x743ae88, hand 0x7438bb4, item 0x743bc74 (base anchor
     * LocalPlayer::handleActorEvent 0x654a460). 1.26.60: 0xb812b4c, 0xb80f504, 0xb809bf8
     * with the same matrix-stack layout (verified through the game's accessors 0xae04bb0 /
     * 0x11a191b8). Native verifies every 64-byte entry prefix and fails closed otherwise.
     */
    public static boolean hasViewModelProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasViewModelProfile() {
        return hasViewModelProfile(currentVersion);
    }

    /**
     * Chunk Borders hooks the in-game screen world pass helper (RVA 0x747c2f0)
     * and draws through the tessellator helpers (RVA 0x62b6790 / 0x62b82a4 /
     * 0x62b6828 / 0x62b6d34 / 0x62b6e70 / 0x74131ac) on 1.21.80, or
     * LevelRendererPlayer::renderLevel (RVA 0xb7b2b50) with the tessellator
     * helpers at RVA 0xac2a360 / 0xac2c6c8 / 0xac2a408 / 0xac2a9bc /
     * 0xac2ac58 / 0xb769d24 on 1.26.60. All entry prefixes and the
     * LevelRendererPlayer / ScreenContext offsets were verified against those
     * two builds only, so the native module must stay off everywhere else and
     * fail closed instead of guessing.
     */
    public static boolean hasChunkBordersProfile(String version) {
        int[] parts = parseNormalized(version);
        if (parts == null || parts.length < 3) {
            return false;
        }
        if (parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99)) {
            return true;
        }
        return is12660ProfileVersion(version);
    }

    public static boolean hasChunkBordersProfile() {
        return hasChunkBordersProfile(currentVersion);
    }

    /**
     * The nametag icon resolves the {@code LocalPlayer} primary vtable through its RTTI
     * typeinfo to detect the local player. On 1.21.80 it hooks {@code HudNameTagRenderer::render}
     * (vtable slot 17) and reads the rectangle from the 6th argument. On 1.26.60 the renderer has
     * no out-buffer argument, so it hooks the nametag background helper (RVA 0x99d2968), accepts
     * only calls returning to the renderer (0x9a289d4) and reads the rectangle from its float
     * arguments. Native verifies both entries and fails closed everywhere else.
     */
    public static boolean hasNametagProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasNametagProfile() {
        return hasNametagProfile(currentVersion);
    }

    /**
     * The tab list hooks {@code PlayerListPacket_handler} through the unique 32-byte pack19
     * body pattern at function+0x10 and reads the packet's entry vector (stride 0x240, type
     * byte at +0x48, UUID at entry+0x08, libc++ name string at entry+0x18). The handler
     * prologue, packet layout and pattern were verified against 1.21.80 only, so the native
     * module must stay off everywhere else and fail closed instead of guessing.
     */
    public static boolean hasTabListProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasTabListProfile() {
        return hasTabListProfile(currentVersion);
    }

    /**
     * The Quick Perspective button cycles the view without synthetic F5 key events (which made
     * Android treat the device as having a hardware keyboard and broke the chat soft keyboard).
     * It uses the shared {@code VanillaCameraAPI} perspective-getter hook; vtable slot 7 and its
     * forwarding thunk (RVA 0x4bae508) were byte-verified against 1.21.80 only. Other builds
     * keep the old key-event fallback.
     */
    public static boolean hasCameraPerspectiveProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 21 && parts[2] == 80
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasCameraPerspectiveProfile() {
        return hasCameraPerspectiveProfile(currentVersion);
    }

    /**
     * The attack CPS counter polls a native counter incremented by hooks on
     * {@code LocalPlayer::swing} (primary vtable slot 112 on 1.21.80, slot 110 on
     * 1.26.60) and the shared touch attack action handler that counts air taps.
     * 1.21.80: swing RVA 0x6543f10, action handler 0x5efd0b4. 1.26.60: swing RVA
     * 0xaf60d78 (three-argument signature, forwarded unchanged), action handler
     * 0x9b6db54. Native verifies the entry bytes of both hooks and fails closed
     * everywhere else.
     */
    public static boolean hasAttackCpsProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasAttackCpsProfile() {
        return hasAttackCpsProfile(currentVersion);
    }

    /**
     * Auto Clicker schedules synthetic attacks on the game thread from a hook on
     * {@code LocalPlayer::tick} (primary vtable slot 25 on both builds) and drives
     * them through the shared touch attack action handler.
     * 1.21.80: ClientInstance::getLocalPlayer vtable slot 0x108 / RVA 0x5f0f440,
     * action handler 0x5efd0b4 (verified BL at 0x5efa20c).
     * 1.26.60: getLocalPlayer slot 0xf8 / RVA 0x9b7f610, tick RVA 0xaf5e460,
     * action handler 0x9b6db54 (verified BL at 0x9b6bc68 in the
     * button.destroy_or_attack lambda). Native verifies the vtable slots, entry
     * prefixes and BL bytes and fails closed everywhere else, so other builds
     * keep the module off.
     */
    public static boolean hasAutoClickerProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && ((parts[1] == 21 && parts[2] == 80)
                || is12660ProfileVersion(version))
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasAutoClickerProfile() {
        return hasAutoClickerProfile(currentVersion);
    }

    /**
     * The bundled Preloader rules are ordered from newest minimum version to oldest.
     * From 1.26.60 onward they try the 1.26.60 signature family; if a signature no
     * longer matches, native hooks fail closed and the global Mod Menu is used.
     */
    public static boolean hasPreloaderMenuHookProfile(String version) {
        return isAtLeast(version, "1.26.30.0") && isSupportedVersion(version);
    }

    private static int[] parseNormalized(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }

        Matcher matcher = VERSION_PATTERN.matcher(value);
        if (!matcher.find()) {
            return null;
        }

        String[] tokens = matcher.group(1).split("\\.");
        List<Integer> parsed = new ArrayList<>(tokens.length + 1);
        try {
            for (String token : tokens) {
                parsed.add(Integer.parseInt(token));
            }
        } catch (NumberFormatException exception) {
            return null;
        }

        // Normalize the post-1.21 Bedrock version scheme: 26.60 -> 1.26.60.
        if (!parsed.isEmpty() && parsed.get(0) == 26) {
            parsed.add(0, 1);
        }

        int[] result = new int[parsed.size()];
        for (int i = 0; i < parsed.size(); i++) {
            result[i] = parsed.get(i);
        }
        return result;
    }

    private static int compare(int[] left, int[] right) {
        int count = Math.max(left.length, right.length);
        for (int i = 0; i < count; i++) {
            int leftPart = i < left.length ? left[i] : 0;
            int rightPart = i < right.length ? right[i] : 0;
            if (leftPart != rightPart) {
                return Integer.compare(leftPart, rightPart);
            }
        }
        return 0;
    }
}
