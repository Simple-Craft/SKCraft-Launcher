// Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
// Please see LICENSE.txt for license information.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { connect } from "node:net";
import { handler } from "./bunny_sdk.ts";

const digest = (algorithm: string, data: Uint8Array | string) => createHash(algorithm).update(data).digest("hex");
const TOKEN = "alice." + "a1B2".repeat(10);
const FILE = crypto.getRandomValues(new Uint8Array(65536)); // More than one chunk is made of it below
const SMALL = FILE.slice(0, 100); // For requests that are refused before the file is read
const SHA1 = digest("sha1", FILE);

/** A storage zone that checks uploads like Bunny does. */
class Storage {
  files = new Map<string, Uint8Array>();
  requests: string[] = [];
  /** Keep only this many bytes of an upload, and still say that it worked. */
  keepOnly?: number;
  refuse = false;

  async answer(request: Request): Promise<Response> {
    const path = decodeURIComponent(new URL(request.url).pathname);
    this.requests.push(`${request.method} ${path}`);
    if (request.headers.get("AccessKey") !== "storage-key") return new Response("", { status: 401 });
    if (request.method === "PUT") {
      const data = new Uint8Array(await request.arrayBuffer()); // Fails when the upload is cut off
      if (this.refuse) return new Response("no room", { status: 507 });
      if (digest("sha256", data).toUpperCase() !== request.headers.get("Checksum")) return new Response("", { status: 400 });
      this.files.set(path, data.slice(0, this.keepOnly));
      return new Response("{}", { status: 201 });
    }
    const file = this.files.get(path);
    if (request.method === "DELETE") this.files.delete(path);
    return file ? new Response(file as BodyInit) : new Response("", { status: 404 });
  }
}

/** Serve on a free port, and give the address and a way to stop. */
async function serve(answer: (request: Request) => Promise<Response>) {
  let server!: { shutdown(): Promise<void> };
  const port = await new Promise<number>((resolve) => {
    server = Deno.serve({
      hostname: "127.0.0.1",
      port: 0,
      onListen: (address) => resolve(address.port),
      onError: () => new Response("", { status: 500 }),
    }, answer);
  });
  return { address: `http://127.0.0.1:${port}`, stop: () => server.shutdown() };
}

function test(name: string, run: (storage: Storage, address: string) => Promise<void>) {
  // Connections that are cut off on purpose are not tidied up in time for the leak check
  Deno.test({ name, sanitizeOps: false, sanitizeResources: false }, async () => {
    const storage = new Storage();
    const zone = await serve((request) => storage.answer(request));
    Deno.env.set("STORAGE_HOSTNAME", zone.address);
    Deno.env.set("STORAGE_ZONE", "zone");
    Deno.env.set("STORAGE_ACCESS_KEY", "storage-key");
    Deno.env.set("UPLOAD_TOKEN_ALICE", digest("sha256", TOKEN));
    await import("../upload.ts");
    const script = await serve((request) => handler(request));
    try {
      await run(storage, script.address);
    } finally {
      await script.stop();
      await zone.stop();
    }
  });
}

async function send(address: string, path: string, options: { data?: Uint8Array; token?: string; headers?: Record<string, string> } = {}) {
  const { data, token = TOKEN, headers } = options;
  const response = await fetch(address + path, {
    method: data ? "PUT" : "GET",
    body: data as BodyInit | undefined,
    headers: { Authorization: `Bearer ${token}`, ...(data ? { "X-SHA256": digest("sha256", data) } : {}), ...headers },
  });
  return { status: response.status, body: await response.json() };
}

test("stores a file once, and only in the vendor folder", async (storage, address) => {
  const path = `/vendor/${SHA1}/${encodeURIComponent("Mod [1.21] + it's #1.jar")}`;
  const stored = `/zone/sklauncher/vendor/${SHA1}/Mod [1.21] + it's #1.jar`;
  assert.deepEqual(await send(address, path), { status: 200, body: { stored: false, maxBytes: 150_000_000 } });
  assert.deepEqual(await send(address, path, { data: FILE }), { status: 201, body: { stored: true, uploaded: true } });
  assert.deepEqual([...storage.files.keys()], [stored]);
  assert.deepEqual(storage.files.get(stored), FILE);

  assert.deepEqual(await send(address, path), { status: 200, body: { stored: true, maxBytes: 150_000_000 } });
  assert.deepEqual(await send(address, path, { data: FILE }), { status: 200, body: { stored: true, uploaded: false } });
  assert.equal(storage.requests.filter((request) => request.startsWith("PUT")).length, 1);
});

test("takes the other kinds of hash", async (storage, address) => {
  for (const algorithm of ["sha256", "sha512"]) {
    assert.equal((await send(address, `/vendor/${digest(algorithm, FILE)}/mod.jar`, { data: FILE })).status, 201);
  }
  assert.equal(storage.files.size, 2);
});

test("knows people by their token", async (storage, address) => {
  assert.deepEqual((await send(address, "/whoami")).body.name, "alice");
  for (const token of ["", "alice", "alice." + "x".repeat(40), TOKEN + "x", TOKEN.replace("alice", "bob"), digest("sha256", TOKEN)]) {
    assert.equal((await send(address, "/whoami", { token })).status, 401, token);
    assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { token, data: SMALL })).status, 401, token);
  }
  Deno.env.delete("UPLOAD_TOKEN_ALICE");
  assert.equal((await send(address, "/whoami")).status, 401, "removed");
  assert.deepEqual(storage.requests, []);
});

test("refuses other paths", async (storage, address) => {
  const paths = [
    "/", "/packages.json", "/vendor/mod.jar", `/packs/${SHA1}/mod.jar`, `/vendor/${SHA1}/folder/mod.jar`,
    `/vendor/${SHA1}/..%2f..%2fpackages.jar`, `/vendor/${SHA1}/..%5cmod.jar`, `/vendor/${SHA1}/%2e%2e/mod.jar`,
    `/vendor/${SHA1}/.jar`, `/vendor/${SHA1}/packages.json`, `/vendor/${SHA1}/mod.jar%00`, `/vendor/${SHA1}/%ff.jar`,
    `/vendor/${SHA1.toUpperCase()}/mod.jar`, `/vendor/${"0".repeat(32)}/mod.jar`, `/vendor/${"z".repeat(40)}/mod.jar`,
  ];
  for (const path of paths) {
    const { status } = await send(address, path, { data: SMALL });
    assert.ok(status === 400 || status === 404, `${path}: ${status}`);
  }
  assert.deepEqual(storage.requests, []);
});

test("refuses a file that isn't what the path or the checksum says", async (storage, address) => {
  const other = await send(address, `/vendor/${"0".repeat(40)}/mod.jar`, { data: FILE });
  assert.equal(other.status, 422);
  assert.match(other.body.error, /not the right file/);
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE, headers: { "X-SHA256": "0".repeat(64) } })).status, 502);
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE, headers: { "X-SHA256": "" } })).status, 400);
  assert.equal(storage.files.size, 0);
});

test("removes a file that storage kept only a part of", async (storage, address) => {
  storage.keepOnly = 1000;
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE })).status, 502);
  assert.equal(storage.files.size, 0);
});

test("replaces a damaged file, and reports what storage says", async (storage, address) => {
  const stored = `/zone/sklauncher/vendor/${SHA1}/mod.jar`;
  storage.files.set(stored, FILE.slice(0, 10));
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`)).body.stored, false);
  storage.refuse = true;
  const refused = await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE });
  assert.equal(refused.status, 502);
  assert.match(refused.body.error, /507 no room/);
  storage.refuse = false;
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE })).status, 201);
  assert.deepEqual(storage.files.get(stored), FILE);
});

/** Send the headers of an upload and a part of the file, then hang up. */
function sendRaw(address: string, length: number, data: Uint8Array): Promise<string> {
  return new Promise((resolve) => {
    let answer = "";
    const socket = connect(Number(new URL(address).port), "127.0.0.1", () => {
      socket.write(`PUT /vendor/${SHA1}/mod.jar HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer ${TOKEN}\r\n` +
        `X-SHA256: ${digest("sha256", FILE)}\r\nContent-Length: ${length}\r\n\r\n`);
      socket.write(data);
    });
    const hangUp = setTimeout(() => socket.destroy(), 500);
    socket.on("data", (data) => answer += data);
    socket.on("error", () => {});
    socket.on("close", () => {
      clearTimeout(hangUp);
      resolve(answer);
    });
  });
}

test("keeps nothing of an upload that is cut off or too large", async (storage, address) => {
  await sendRaw(address, FILE.length, FILE.slice(0, 30000));
  await new Promise((resolve) => setTimeout(resolve, 300));
  assert.equal(storage.files.size, 0);
  assert.match(await sendRaw(address, 150_000_001, FILE.slice(0, 10)), /^HTTP\/1.1 413/);
  assert.equal((await send(address, `/vendor/${SHA1}/mod.jar`, { data: FILE })).status, 201);
});

test("says which setting is missing, but not its value", async (_, address) => {
  Deno.env.delete("STORAGE_ACCESS_KEY");
  const { status, body } = await send(address, `/vendor/${SHA1}/mod.jar`);
  assert.equal(status, 500);
  assert.match(body.error, /STORAGE_ACCESS_KEY is missing/);
});
