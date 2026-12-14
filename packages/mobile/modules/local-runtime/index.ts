import { requireOptionalNativeModule } from "expo-modules-core";
import { Platform } from "react-native";

export type LocalRuntimeStatus = {
  supported: boolean;
  installed: boolean;
  running: boolean;
  installing: boolean;
  state: string;
  mobileEnabled: boolean;
  progress: number;
  message: string;
  error: string | null;
  distro: string;
  engine: string;
  nodeVersion: string | null;
  home: string;
};

type LocalRuntimeNative = {
  getStatus(): Promise<LocalRuntimeStatus>;
  enableMobileAccess(): Promise<{ hostId: string; port: number; password: string }>;
  disableMobileAccess(): Promise<void>;
  install(): Promise<void>;
  start(): Promise<void>;
  stop(): Promise<void>;
  remove(): Promise<void>;
  setKeepAwake(enabled: boolean): Promise<void>;
  getKeepAwake(): Promise<boolean>;
  selfCheck(): Promise<{ ok: boolean; message: string }>;
};

const native = Platform.OS === "android"
  ? requireOptionalNativeModule<LocalRuntimeNative>("AOLocalRuntime")
  : null;

export const localRuntimeAvailable = native !== null;

export function getLocalRuntimeStatus(): Promise<LocalRuntimeStatus> {
  return native ? native.getStatus() : Promise.resolve({
    supported: false,
    installed: false,
    running: false,
    installing: false,
    state: "empty",
    mobileEnabled: false,
    progress: 0,
    message: "On-device Linux is available in Android builds.",
    error: null,
    distro: "Ubuntu 24.04",
    engine: "TAWCROOT",
    nodeVersion: null,
    home: "/root",
  });
}

export function enableLocalMobileAccess(): Promise<{ hostId: string; port: number; password: string }> {
  return native ? native.enableMobileAccess() : Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function disableLocalMobileAccess(): Promise<void> {
  return native?.disableMobileAccess() ?? Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function installLocalRuntime(): Promise<void> {
  return native?.install() ?? Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function startLocalRuntime(): Promise<void> {
  return native?.start() ?? Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function stopLocalRuntime(): Promise<void> {
  return native?.stop() ?? Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function removeLocalRuntime(): Promise<void> {
  return native?.remove() ?? Promise.reject(new Error("On-device Linux is only available on Android."));
}

export function setLocalRuntimeKeepAwake(enabled: boolean): Promise<void> {
  return native?.setKeepAwake(enabled) ?? Promise.resolve();
}

export function getLocalRuntimeKeepAwake(): Promise<boolean> {
  return native?.getKeepAwake() ?? Promise.resolve(false);
}

export function checkLocalRuntime(): Promise<{ ok: boolean; message: string }> {
  return native?.selfCheck() ?? Promise.resolve({ ok: false, message: "Build the Android app to check the local runtime." });
}
