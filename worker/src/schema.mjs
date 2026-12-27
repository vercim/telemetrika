const UUID_V4 = /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i;
const VERSION = /^[0-9][0-9A-Za-z.+_-]*(?: [0-9A-Za-z.+_-]+)*$/;
const isVersion = (value) => typeof value === "string"
  && value.length <= 64 && VERSION.test(value) && value === value.trim();

const isObject = (value) => value !== null && typeof value === "object" && !Array.isArray(value);
const isBoolean = (value) => typeof value === "boolean";
const isCameraValue = (value) => Number.isFinite(value) && value >= 0 && value <= 1000;
const isNoiseOctaves = (value) => Number.isInteger(value) && value >= 0 && value <= 32;

function matchesFields(fields, schema) {
  if (!isObject(fields)) return false;
  const entries = Object.entries(fields);
  return entries.length > 0 && entries.every(([key, value]) =>
    schema.has(key) && (value === null || schema.get(key)(value)));
}

const settings = new Map([["master_intensity", isCameraValue]]);
const experimentalFeatures = new Map([
  ["walk_bob", new Map([
    ["enabled", isBoolean],
    ["intensity", isCameraValue],
    ["frequency", isCameraValue],
    ["vertical_multiplier", isCameraValue],
    ["sprint_multiplier", isCameraValue],
  ])],
  ["bow_draw_tilt", new Map([["enabled", isBoolean]])],
  ["bow_crosshair_shrink", new Map([
    ["enabled", isBoolean],
    ["amount", isCameraValue],
  ])],
]);

function isExperimentalFeatures(value) {
  return isObject(value) && Object.entries(value).every(([key, feature]) => {
    if (isBoolean(feature)) return /^[a-z][a-z0-9_]{0,63}$/.test(key);
    const schema = experimentalFeatures.get(key);
    return schema !== undefined && (feature === null || matchesFields(feature, schema));
  });
}

const effectFlags = new Map([
  "disable_in_creative_flight",
  "enable_effects_third_person",
  "enable_effects_second_person",
  "enable_vanilla_fov",
  "breath_enabled",
  "idle_enabled",
  "walk_bob_enabled",
  "landing_enabled",
  "damage_enabled",
  "camera_sway_enabled",
  "jump_enabled",
  "strafe_tilt_enabled",
  "forward_tilt_enabled",
  "crouch_enabled",
  "mouse_lead_enabled",
  "hit_enabled",
  "eat_enabled",
  "bow_enabled",
  "bow_draw_tilt_enabled",
  "bow_crosshair_shrink_enabled",
  "explosion_enabled",
  "lightning_enabled",
].map((key) => [key, isBoolean]));

const effectSettings = new Map([
  ...[
    "breath_intensity",
    "idle_intensity",
    "idle_frequency",
    "idle_tremor_scale",
    "walk_bob_intensity",
    "walk_bob_frequency",
    "walk_bob_vertical_mult",
    "sprint_bob_mult",
    "landing_intensity",
    "landing_pitch_max",
    "landing_roll_max",
    "landing_yaw_max",
    "damage_intensity",
    "damage_decay",
    "turn_sway",
    "max_turn_roll",
    "sway_yaw_lag",
    "sway_pitch_lag",
    "jump_intensity",
    "jump_decay",
    "strafe_tilt_intensity",
    "strafe_tilt_decay",
    "forward_tilt_intensity",
    "forward_tilt_decay",
    "crouch_intensity",
    "mouse_sway_scale",
    "vertical_drift_intensity",
    "mouse_sway_smoothing",
    "hit_intensity",
    "hit_decay",
    "eat_intensity",
    "eat_sway_amount",
    "bow_recoil_intensity",
    "bow_recoil_decay",
    "bow_concentration",
    "bow_crosshair_shrink",
    "explosion_intensity",
    "explosion_max_distance",
    "explosion_decay",
  ].map((key) => [key, isCameraValue]),
  ["noise_octaves", isNoiseOctaves],
  ["camera_sway_mode", (value) => ["lag", "lead"].includes(value)],
  ["eat_sway_direction", (value) => ["right", "left", "random"].includes(value)],
]);

const projects = new Map([
  ["handycam", new Map([
    ["minecraft_version", isVersion],
    ["loader", (value) => ["fabric", "forge", "neoforge"].includes(value)],
    ["mod_version", isVersion],
    ["config_version", (value) => Number.isSafeInteger(value) && value >= 5],
    ["settings", (value) => matchesFields(value, settings)],
    ["experimental_features", isExperimentalFeatures],
    ["effects_enabled", isBoolean],
    ["master_intensity", isCameraValue],
    ["effect_flags", (value) => matchesFields(value, effectFlags)],
    ["effect_settings", (value) => matchesFields(value, effectSettings)],
  ])],
]);

export function validateSnapshot(payload) {
  if (!isObject(payload) || Object.keys(payload).length !== 3
      || !["project_id", "installation_id", "fields"].every((key) => Object.hasOwn(payload, key))) {
    return null;
  }
  const { project_id, installation_id, fields } = payload;
  const schema = projects.get(project_id);
  if (!schema || typeof installation_id !== "string" || installation_id.length !== 36
      || !UUID_V4.test(installation_id) || !matchesFields(fields, schema)) {
    return null;
  }
  return { project_id, installation_id: installation_id.toLowerCase(), fields };
}
