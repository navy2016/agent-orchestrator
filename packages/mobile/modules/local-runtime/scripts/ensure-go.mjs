import { createHash } from "node:crypto";
import { createWriteStream, existsSync } from "node:fs";
import { mkdir, readFile, rename, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";

const version = "1.27.4";
const checksums = {
  "linux-amd64": "7226736c2339719cda28fbf3a54d71aa63bcefe376e98cef00034268dab24840",
  "linux-arm64": "3392582988a273a87ab5043ee1b2c9c17a2c3c00580bf9326c47a2e0aaaeac92",
  "darwin-arm64": "91a44a2b8a716600ad94a4f143e156116620db8828086a6e3602291be9bd0bb4",
  "darwin-amd64": "2b799377704ef12db39bd254995d5c348c9cc8d86562ca817724390e56c38f43",
};

function parseVersion(command) {
  const result = spawnSync(command, ["version"], { encoding: "utf8" });
  if (result.status !== 0) return null;
  const match = /go(\d+)\.(\d+)\.(\d+)/.exec(result.stdout);
  return match ? match.slice(1).map(Number) : null;
}

function newEnough(found) {
  if (!found) return false;
  const want = version.split(".").map(Number);
  for (let i = 0; i < want.length; i++) {
    if (found[i] !== want[i]) return found[i] > want[i];
  }
  return true;
}

const systemGo = process.env.GO || "go";
if (newEnough(parseVersion(systemGo))) {
  process.stdout.write(systemGo);
  process.exit(0);
}

const goos = process.platform === "darwin" ? "darwin" : process.platform === "linux" ? "linux" : null;
const goarch = process.arch === "x64" ? "amd64" : process.arch === "arm64" ? "arm64" : null;
const platform = goos && goarch ? `${goos}-${goarch}` : "";
const checksum = checksums[platform];
if (!checksum) throw new Error(`Go ${version} bootstrap is unavailable for ${process.platform}/${process.arch}; install Go ${version} and retry.`);

const cache = join(tmpdir(), `ao-go-${version}-${platform}`);
const goBinary = join(cache, "go", "bin", "go");
if (existsSync(goBinary) && newEnough(parseVersion(goBinary))) {
  process.stdout.write(goBinary);
  process.exit(0);
}

const filename = `go${version}.${goos}-${goarch}.tar.gz`;
const archive = join(cache, filename);
const partial = `${archive}.part`;
await rm(cache, { recursive: true, force: true });
await mkdir(cache, { recursive: true });
const response = await fetch(`https://dl.google.com/go/${filename}`);
if (!response.ok || !response.body) throw new Error(`Go ${version} download failed (${response.status}).`);
await pipeline(Readable.fromWeb(response.body), createWriteStream(partial, { mode: 0o600 }));
const digest = createHash("sha256").update(await readFile(partial)).digest("hex");
if (digest !== checksum) {
  await rm(partial, { force: true });
  throw new Error(`Go ${version} archive failed SHA-256 verification.`);
}
await rename(partial, archive);
const extracted = spawnSync("tar", ["-xzf", archive, "-C", cache], { encoding: "utf8" });
if (extracted.status !== 0) throw new Error(`Could not extract Go ${version}: ${extracted.stderr || extracted.error}`);
await rm(archive, { force: true });
if (!newEnough(parseVersion(goBinary))) throw new Error(`Go ${version} bootstrap did not produce a working compiler.`);
process.stdout.write(goBinary);
