import { Stack, useFocusEffect, useLocalSearchParams, useRouter } from "expo-router";
import { useCallback, useEffect, useState } from "react";
import { Alert, View } from "react-native";
import { getLocalRuntimeKeepAwake, getLocalRuntimeStatus, installLocalRuntime, localRuntimeAvailable, removeLocalRuntime, setLocalRuntimeKeepAwake, startLocalRuntime, stopLocalRuntime, checkLocalRuntime, enableLocalMobileAccess, disableLocalMobileAccess, type LocalRuntimeStatus } from "../../modules/local-runtime";
import { findHost } from "../../lib/hosts";
import { setPendingLocalRuntimeConnection } from "../../lib/localRuntimeConnection";
import { SettingsButtonRow, SettingsForm, SettingsMeterRow, SettingsSection, SettingsStatusRow, SettingsToggleRow, SettingsValueRow } from "../../lib/SettingsForm";
import { useTheme } from "../../lib/ThemeProvider";

export { RouteErrorBoundary as ErrorBoundary } from "../../lib/RouteErrorBoundary";

const EMPTY_STATUS: LocalRuntimeStatus = {
  supported: false,
  installed: false,
  running: false,
  installing: false,
  state: "empty",
  mobileEnabled: false,
  progress: 0,
  message: "Ubuntu is not installed.",
  error: null,
  distro: "Ubuntu 24.04",
  engine: "TAWCROOT",
  nodeVersion: null,
  home: "/root",
};

export default function LocalRuntimeScreen() {
  const router = useRouter();
  const { from } = useLocalSearchParams<{ from?: string }>();
  const theme = useTheme();
  const [status, setStatus] = useState(EMPTY_STATUS);
  const [keepAwake, setKeepAwake] = useState(false);
  const [busy, setBusy] = useState(false);
  const [checkMessage, setCheckMessage] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    const next = await getLocalRuntimeStatus();
    setStatus(next);
  }, []);

  useFocusEffect(useCallback(() => {
    let active = true;
    const poll = () => { void getLocalRuntimeStatus().then((next) => { if (active) setStatus(next); }).catch(() => {}); };
    poll();
    const timer = setInterval(poll, 1500);
    return () => { active = false; clearInterval(timer); };
  }, []));

  useEffect(() => {
    void getLocalRuntimeKeepAwake().then(setKeepAwake).catch(() => {});
  }, []);

  const perform = useCallback(async (operation: () => Promise<void>) => {
    setBusy(true);
    try {
      await operation();
      await refresh();
    } catch (error) {
      Alert.alert("On-device runtime", error instanceof Error ? error.message : String(error));
    } finally {
      setBusy(false);
    }
  }, [refresh]);

  const install = () => Alert.alert(
    "Install Ubuntu 24.04?",
    "Setup downloads Ubuntu, Node.js and coding tools into AO. Keep at least 3 GB free and stay connected to the internet. Projects stay in the app storage and are removed if you uninstall AO.",
    [
      { text: "Cancel", style: "cancel" },
      { text: "Install", onPress: () => { void perform(installLocalRuntime); } },
    ],
  );
  const start = () => Alert.alert(
    "Start local engine preview?",
    "The AO daemon will run on this phone. Other Android apps with network access can reach its local control API. Use a test environment until app-private transport is available.",
    [
      { text: "Cancel", style: "cancel" },
      { text: "Start engine", onPress: () => { void perform(startLocalRuntime); } },
    ],
  );
  const stop = () => perform(stopLocalRuntime);
  const check = () => perform(async () => {
    const result = await checkLocalRuntime();
    setCheckMessage(result.message);
    Alert.alert(result.ok ? "Environment check passed" : "Environment check", result.message);
  });
  const remove = () => Alert.alert(
    "Remove Ubuntu environment?",
    "This removes the local AO database, projects and agent settings stored inside Ubuntu.",
    [
      { text: "Cancel", style: "cancel" },
      { text: "Remove", style: "destructive", onPress: () => { void perform(removeLocalRuntime); } },
    ],
  );
  const setWake = (enabled: boolean) => {
    setKeepAwake(enabled);
    void setLocalRuntimeKeepAwake(enabled).catch((error) => Alert.alert("Keep awake", String(error)));
  };
  const connect = async () => {
    setBusy(true);
    try {
      const runtime = await enableLocalMobileAccess();
      if (!runtime.hostId || runtime.port < 1) throw new Error("The authenticated Mobile API did not return a usable address.");
      const paired = await findHost(runtime.hostId);
      const password = runtime.password || paired?.token;
      if (!password) throw new Error("This phone does not have the saved access password. Disable Mobile API, then enable it again to create a new one.");
      setPendingLocalRuntimeConnection({
        host: "127.0.0.1",
        httpPort: String(runtime.port),
        muxPort: String(runtime.port),
        secure: false,
        password,
        hostId: runtime.hostId,
      });
      router.push({ pathname: "/connect", params: { local: "1", from: from === "onboarding" ? "onboarding" : "runtime" } });
    } catch (error) {
      Alert.alert("Connect this phone", error instanceof Error ? error.message : String(error));
    } finally {
      setBusy(false);
      await refresh();
    }
  };
  const confirmConnect = () => Alert.alert(
    "Enable authenticated Mobile API?",
    "AO will open its password-protected mobile listener on your local network. Traffic is not encrypted; only enable it on a trusted network. It closes when you stop AO.",
    [
      { text: "Cancel", style: "cancel" },
      { text: "Enable and connect", onPress: () => { void connect(); } },
    ],
  );
  const disableMobile = () => Alert.alert(
    "Disable Mobile API?",
    "This closes the authenticated network listener. This phone can reconnect after you enable it again.",
    [
      { text: "Cancel", style: "cancel" },
      { text: "Disable", style: "destructive", onPress: () => { void perform(disableLocalMobileAccess); } },
    ],
  );

  const statusLabel = status.state === "starting" ? "Starting" : status.state === "stopping" ? "Stopping" : status.installing
    ? `Setting up · ${status.progress}%`
    : status.running ? "Running"
      : status.installed ? "Stopped" : "Not installed";
  const statusTone = status.running ? "good" : status.error ? "bad" : "default";

  return (
    <View style={{ flex: 1, backgroundColor: theme.bgBase }}>
      <Stack.Screen options={{ title: "Engine and runtime environment", contentStyle: { backgroundColor: theme.bgBase } }} />
      <SettingsForm testID="local-runtime-settings">
        <SettingsSection title="Engine preview" footer={status.supported ? "This experimental runtime targets Ubuntu 24.04. The environment is stored inside AO's private app data." : "This runtime requires an Android 10 or newer 64-bit ARM device."}>
          <SettingsValueRow icon="device" label="Execution engine" value="TAWCROOT · rootless" testID="local-runtime-engine" />
          <SettingsValueRow icon="device" label="Runtime system" value="Ubuntu 24.04 · ARM64" testID="local-runtime-distro" />
        </SettingsSection>

        <SettingsSection title="AO on this phone" footer={status.error ?? checkMessage ?? status.message}>
          <SettingsStatusRow
            icon="status"
            label="Local AO daemon"
            status={statusLabel}
            tone={statusTone}
            onPress={() => { void refresh(); }}
            testID="local-runtime-status"
          />
          {status.installing ? (
            <SettingsMeterRow
              icon="device"
              label="Environment setup"
              value={`${status.progress}%`}
              fraction={status.progress / 100}
              detail={status.message}
              testID="local-runtime-progress"
            />
          ) : null}
          <SettingsValueRow icon="github" label="Node.js" value={status.nodeVersion ?? (status.installed ? "24.22.1" : "Installed during setup")} />
          <SettingsValueRow icon="terminal" label="Home directory" value={status.home} />
          {status.installed && !status.running ? (
            <SettingsButtonRow icon="refresh" label="Start engine" disabled={busy || status.installing} loading={busy} onPress={start} testID="local-runtime-start" />
          ) : null}
          {status.running ? (
            <>
              <SettingsButtonRow icon="refresh" label="Restart engine" disabled={busy || status.installing} loading={busy} onPress={() => { void perform(async () => { await stopLocalRuntime(); await startLocalRuntime(); }); }} testID="local-runtime-restart" />
              <SettingsButtonRow icon="cancel" label="Stop engine" disabled={busy || status.state === "stopping"} onPress={stop} testID="local-runtime-stop" />
            </>
          ) : null}
          {status.installed ? (
            <SettingsButtonRow icon="status" label="Check environment" disabled={busy || status.installing} onPress={() => { void check(); }} testID="local-runtime-check" />
          ) : null}
          {!status.installed && !status.installing ? (
            <SettingsButtonRow icon="device" label="Install Ubuntu 24.04" disabled={!localRuntimeAvailable || !status.supported || busy} loading={busy} onPress={install} testID="local-runtime-install" />
          ) : null}
          {status.installed && !status.running && !status.installing ? (
            <SettingsButtonRow icon="remove" label="Remove Ubuntu environment" destructive disabled={busy} onPress={remove} testID="local-runtime-remove" />
          ) : null}
        </SettingsSection>

        <SettingsSection
          title="Authenticated mobile API"
          footer="Enabling this starts AO's password-protected mobile listener on Wi-Fi. Connection traffic uses plain HTTP. Stop AO or disable this listener to close it."
        >
          <SettingsValueRow
            icon="status"
            label="Network listener"
            value={status.mobileEnabled ? "Enabled · password protected" : "Off"}
            tone={status.mobileEnabled ? "good" : "default"}
            testID="local-runtime-mobile-status"
          />
          {status.running && !status.mobileEnabled ? (
            <SettingsButtonRow icon="addMachine" label="Enable Mobile API and connect" disabled={busy} loading={busy} onPress={confirmConnect} testID="local-runtime-connect" />
          ) : null}
          {status.running && status.mobileEnabled ? (
            <SettingsButtonRow icon="addMachine" label="Connect this phone" disabled={busy} loading={busy} onPress={() => { void connect(); }} testID="local-runtime-connect" />
          ) : null}
          {status.running && status.mobileEnabled ? (
            <SettingsButtonRow icon="remove" label="Disable Mobile API" destructive disabled={busy} onPress={disableMobile} testID="local-runtime-mobile-disable" />
          ) : null}
        </SettingsSection>

        <SettingsSection title="Background execution" footer="Android may stop long-running work on some devices. Keep awake uses more battery and can be enabled while AO is running.">
          <SettingsToggleRow icon="device" label="Keep awake" value={keepAwake} disabled={!status.running} onValueChange={setWake} testID="local-runtime-keep-awake" />
        </SettingsSection>

        <SettingsSection title="Agent access" footer="AO runs locally without a desktop or Orchestrator Cloud account. Agent model providers may still need an internet connection. Local model inference is not included in this runtime yet.">
          <SettingsValueRow icon="credential" label="Agent CLI" value={status.installed ? "Qwen Code 0.30.0" : "Installed during setup"} />
          <SettingsValueRow icon="status" label="AO Cloud" value="Optional" />
        </SettingsSection>
      </SettingsForm>
    </View>
  );
}
