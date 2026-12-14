import type { ServerConfig } from "./config";

let pendingLocalRuntimeConnection: ServerConfig | null = null;

export function setPendingLocalRuntimeConnection(config: ServerConfig): void {
  pendingLocalRuntimeConnection = config;
}

export function takePendingLocalRuntimeConnection(): ServerConfig | null {
  const current = pendingLocalRuntimeConnection;
  pendingLocalRuntimeConnection = null;
  return current;
}
