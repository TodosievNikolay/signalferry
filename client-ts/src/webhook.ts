const TOLERANCE_SECONDS = 5 * 60;
const SECRET_PREFIX = "whsec_";
const SIGNATURE_PREFIX = "v1,";

/** The webhook must not be trusted; answer with 400 or 401 and ignore the body. */
export class WebhookVerificationError extends Error {
  static {
    this.prototype.name = "WebhookVerificationError";
  }
}

export interface ReceivedWebhook {
  /** `whsec_...`, from the moment when the endpoint was created. */
  secret: string;
  /** All headers of the request: a `Headers` object, or `request.headers` of Node, Express and similar. */
  headers: Headers | Readonly<Record<string, string | readonly string[] | undefined>>;
  /**
   * The body exactly as it has arrived. A parsed one does not work: writing it as JSON again may change bytes. With
   * Express use `express.raw({ type: "application/json" })` for this route.
   */
  body: string | Uint8Array;
}

export interface WebhookEvent {
  /** Stays the same when a webhook is sent again. Remember the ids that you have handled. */
  readonly id: string;
  /** For example `order.created`. */
  readonly type: string;
  /** When the event was accepted, which can be long before this attempt. */
  readonly timestamp: Date;
  /** Somebody has pressed "Send test event", and `data` is invented. */
  readonly test: boolean;
  /** What the sender has written about the event. */
  readonly data: unknown;
}

/**
 * Proves that a webhook came from the sender, was not changed and is not an old one that somebody sends again.
 *
 * @returns what is in the webhook, so that nobody can use it without having waited for the result
 * @throws WebhookVerificationError if the request must be rejected
 */
export async function verifyWebhook({ secret, headers, body }: ReceivedWebhook): Promise<WebhookEvent> {
  if (typeof body !== "string" && !(body instanceof Uint8Array)) {
    throw new TypeError("the body must be the raw text or bytes of the request, not a parsed object");
  }
  const key = decodeSecret(secret);
  const id = header(headers, "webhook-id");
  const timestamp = header(headers, "webhook-timestamp");
  const signatures = header(headers, "webhook-signature");
  if (!id || !timestamp || !signatures) {
    throw new WebhookVerificationError("missing webhook headers");
  }
  if (!/^[0-9]{1,15}$/.test(timestamp)) {
    throw new WebhookVerificationError("timestamp is not a number");
  }
  if (Math.abs(Date.now() / 1000 - Number(timestamp)) > TOLERANCE_SECONDS) {
    throw new WebhookVerificationError("timestamp is outside the allowed tolerance");
  }

  const expected = await sign(key, `${id}.${timestamp}.`, typeof body === "string" ? utf8(body) : body);
  // while a secret is being replaced, there is one signature for the old and one for the new secret
  const genuine = signatures.split(" ").some((candidate) => candidate.startsWith(SIGNATURE_PREFIX)
    && equal(expected, decodeBase64(candidate.slice(SIGNATURE_PREFIX.length))));
  if (!genuine) {
    throw new WebhookVerificationError("no matching signature");
  }
  return read(id, typeof body === "string" ? body : new TextDecoder().decode(body));
}

/** Genuine, but it may come from another service that uses Standard Webhooks and has a different body. */
function read(id: string, body: string): WebhookEvent {
  let content: { type?: unknown; timestamp?: unknown; test?: unknown; data?: unknown } | null = null;
  try {
    content = JSON.parse(body);
  } catch {
    // the same as JSON without the expected fields
  }
  const timestamp = new Date(typeof content?.timestamp === "string" ? content.timestamp : NaN);
  if (typeof content?.type !== "string" || Number.isNaN(timestamp.getTime())) {
    throw new WebhookVerificationError("the signature is right, but the body is not an event of SignalFerry");
  }
  return { id, type: content.type, timestamp, test: content.test === true, data: content.data };
}

function header(headers: ReceivedWebhook["headers"], name: string): string | undefined {
  if (isHeaders(headers)) {
    return headers.get(name) ?? undefined;
  }
  // Node writes the names in lower case, but some platforms leave them as they were sent
  const value = Object.entries(headers).find(([candidate]) => candidate.toLowerCase() === name)?.[1];
  return typeof value === "string" ? value : value?.join(" ");
}

/** Not with instanceof: libraries bring Headers of their own. */
function isHeaders(headers: ReceivedWebhook["headers"]): headers is Headers {
  return typeof headers.get === "function";
}

function decodeSecret(secret: string): Uint8Array<ArrayBuffer> {
  const key = decodeBase64(secret.startsWith(SECRET_PREFIX) ? secret.slice(SECRET_PREFIX.length) : secret);
  if (!key || key.length < 24 || key.length > 64) {
    throw new TypeError("this is not a signing secret");
  }
  return key;
}

async function sign(secret: Uint8Array<ArrayBuffer>, prefix: string, body: Uint8Array): Promise<Uint8Array> {
  const start = utf8(prefix);
  const content = new Uint8Array(start.length + body.length);
  content.set(start);
  content.set(body, start.length);
  const key = await crypto.subtle.importKey("raw", secret, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return new Uint8Array(await crypto.subtle.sign("HMAC", key, content));
}

/** Always looks at all bytes: an ordinary comparison would reveal how many leading bytes were right. */
function equal(expected: Uint8Array, actual: Uint8Array | undefined): boolean {
  if (actual?.length !== expected.length) {
    return false;
  }
  return expected.reduce((difference, byte, i) => difference | (byte ^ actual[i]!), 0) === 0;
}

function decodeBase64(text: string): Uint8Array<ArrayBuffer> | undefined {
  try {
    return Uint8Array.from(atob(text), (char) => char.charCodeAt(0));
  } catch {
    return undefined;
  }
}

function utf8(text: string): Uint8Array {
  return new TextEncoder().encode(text);
}
