// Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
// Please see LICENSE.txt for license information.
//
// A Bunny Edge Script that takes the mod files that a program can't download, so that people can
// add them to a pack without having the storage zone's password. See README.md for the setup.
//
//   GET /whoami                     whose token this is
//   GET /vendor/<hash>/<file name>  whether the file is stored, and complete. Ask this before sending a
//                                   file: a refusal while a file is being sent can look like a lost connection
//   PUT /vendor/<hash>/<file name>  store the file; needs Content-Length and X-SHA256
//
// It can only add files whose contents have the hash in their path. It can't change or delete a
// good file, and it can't write anywhere else, such as to the manifests or the pack files.
import * as BunnySDK from "@bunny.net/edgescript-sdk";
import { Buffer } from "node:buffer";
import { createHash, timingSafeEqual } from "node:crypto";
import process from "node:process";

const MAX_BYTES = 150_000_000; // The largest upload that was tried on Bunny
const HASHES: Record<number, string> = { 40: "sha1", 64: "sha256", 128: "sha512" };

/** An answer that is not a success. The message is shown to the person who uploads. */
class Refusal extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

interface Target {
  algorithm: string;
  hash: string;
  folder: string;
  name: string;
}

function setting(name: string, fallback?: string): string {
  const value = process.env[name] || fallback;
  if (!value) throw new Refusal(500, `The upload script is not set up: ${name} is missing`);
  return value;
}

const json = (value: unknown, status = 200) =>
  new Response(JSON.stringify(value) + "\n", { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });

/**
 * Find out who sent a request. A token is <name>.<random text>, and the setting UPLOAD_TOKEN_<NAME>
 * has its SHA-256, so the settings don't hold anything that can be used to upload.
 */
function authenticate(request: Request): string {
  const match = /^Bearer (([a-z0-9_]{1,32})\.[A-Za-z0-9_-]{32,128})$/.exec(request.headers.get("Authorization") ?? "");
  const expected = match && process.env[`UPLOAD_TOKEN_${match[2].toUpperCase()}`]?.trim().toLowerCase();
  if (!match || !expected || !/^[0-9a-f]{64}$/.test(expected)) throw new Refusal(401, "This upload token is not valid");
  const actual = createHash("sha256").update(match[1]).digest();
  if (!timingSafeEqual(actual, Buffer.from(expected, "hex"))) throw new Refusal(401, "This upload token is not valid");
  return match[2];
}

function parseTarget(pathname: string): Target {
  const parts = pathname.split("/");
  if (parts.length !== 4 || parts[1] !== "vendor") throw new Refusal(404, "The path has to be /vendor/<hash>/<file name>");

  const hash = parts[2];
  const algorithm = HASHES[hash.length];
  if (!algorithm || !/^[0-9a-f]+$/.test(hash)) throw new Refusal(400, "The hash has to be a sha1, sha256 or sha512 in lower case");

  let name: string;
  try {
    name = decodeURIComponent(parts[3]);
  } catch {
    throw new Refusal(400, "The file name is not encoded correctly");
  }
  // deno-lint-ignore no-control-regex
  if (name.length > 200 || name.startsWith(".") || /[\/\\\x00-\x1f\x7f]/.test(name) || !/\.(jar|zip)$/i.test(name)) {
    throw new Refusal(400, "The file name has to be a plain name that ends in .jar or .zip");
  }
  return { algorithm, hash, folder: `${setting("VENDOR_PATH", "sklauncher/vendor").replace(/^\/+|\/+$/g, "")}/${hash}`, name };
}

/** Send a request to the storage zone. Bunny adds these settings when the zone is connected to the script. */
function storage(path: string, init: RequestInit = {}): Promise<Response> {
  const host = setting("STORAGE_HOSTNAME").replace(/\/+$/, "");
  const base = /^https?:\/\//.test(host) ? host : `https://${host}`;
  const headers = { ...(init.headers as Record<string, string>), AccessKey: setting("STORAGE_ACCESS_KEY") };
  return fetch(`${base}/${setting("STORAGE_ZONE")}/${path}`, { ...init, headers });
}

const pathOf = (target: Target) => `${target.folder}/${encodeURIComponent(target.name)}`;

/** Read the stored file and compare its hash with the one in its path. */
async function check(target: Target): Promise<"missing" | "good" | "damaged"> {
  const response = await storage(pathOf(target));
  if (response.status === 404) {
    await response.body?.cancel();
    return "missing";
  }
  if (!response.ok || !response.body) {
    await response.body?.cancel();
    throw new Refusal(502, `Storage answered HTTP ${response.status} when it was asked for the file`);
  }
  const hash = createHash(target.algorithm);
  for await (const chunk of response.body) hash.update(chunk);
  return hash.digest("hex") === target.hash ? "good" : "damaged";
}

async function store(request: Request, target: Target): Promise<Response> {
  const length = Number(request.headers.get("Content-Length") ?? NaN);
  const sha256 = (request.headers.get("X-SHA256") ?? "").toLowerCase();
  if (!Number.isSafeInteger(length) || length <= 0 || !request.body) throw new Refusal(411, "Content-Length is missing");
  if (length > MAX_BYTES) throw new Refusal(413, `The file is larger than ${MAX_BYTES / 1_000_000} MB`);
  if (!/^[0-9a-f]{64}$/.test(sha256)) throw new Refusal(400, "X-SHA256 has to be the SHA-256 of the file");
  if (await check(target) === "good") return json({ stored: true, uploaded: false });

  // The last part is only passed on when the whole file turned out to be right,
  // so storage never gets a complete file with other contents than its path says.
  const hash = createHash(target.algorithm);
  let bytes = 0;
  let held: Uint8Array | undefined;
  let problem: Refusal | undefined;
  const refuse = (message: string) => problem = new Refusal(422, message);
  const checked = request.body.pipeThrough(
    new TransformStream<Uint8Array, Uint8Array>({
      transform(chunk, controller) {
        bytes += chunk.byteLength;
        if (bytes > length) throw refuse("The file is longer than Content-Length says");
        hash.update(chunk);
        if (held) controller.enqueue(held);
        held = chunk;
      },
      flush(controller) {
        if (bytes !== length) throw refuse(`Only ${bytes} of ${length} bytes arrived`);
        if (hash.digest("hex") !== target.hash) throw refuse(`This is not the right file: its ${target.algorithm} is not the one in the path`);
        if (held) controller.enqueue(held);
      },
    }),
  );

  let failure: string | undefined;
  try {
    const response = await storage(pathOf(target), {
      method: "PUT",
      headers: { "Content-Type": "application/java-archive", "Content-Length": String(length), Checksum: sha256.toUpperCase() },
      body: checked,
      duplex: "half",
    } as RequestInit);
    const text = (await response.text()).slice(0, 200);
    if (!response.ok) failure = `Storage refused the file with HTTP ${response.status} ${text}`;
  } catch (e) {
    failure = `The upload was cut off: ${e instanceof Error ? e.message : e}`;
  }

  // Bunny can say that all is well and still have a part of the file, so look at what it has. Something
  // damaged is removed. A good file stays, also if another person uploaded it at the same time.
  const result = await check(target);
  if (result === "damaged") await (await storage(pathOf(target), { method: "DELETE" })).body?.cancel();
  if (problem) throw problem;
  if (failure || result !== "good") throw new Refusal(502, failure ?? "Storage did not keep the whole file. Try again.");
  return json({ stored: true, uploaded: true }, 201);
}

async function handle(request: Request): Promise<Response> {
  const { pathname } = new URL(request.url);
  let who = "-";
  let response: Response;
  let detail = "";
  try {
    who = authenticate(request);
    if (request.method === "GET" && pathname === "/whoami") {
      return json({ name: who, maxBytes: MAX_BYTES });
    }
    const target = parseTarget(pathname);
    if (request.method === "GET") {
      response = json({ stored: await check(target) === "good", maxBytes: MAX_BYTES });
    } else if (request.method === "PUT") {
      response = await store(request, target);
    } else {
      throw new Refusal(405, "Only GET and PUT work here");
    }
  } catch (e) {
    const refusal = e instanceof Refusal ? e : new Refusal(500, "The upload script failed. Its log says why.");
    detail = e instanceof Refusal ? e.message : String(e);
    response = json({ error: refusal.message }, refusal.status);
  }
  console.log(JSON.stringify({ who, method: request.method, path: pathname.slice(0, 400), status: response.status, detail }));
  return response;
}

BunnySDK.net.http.serve(handle);
