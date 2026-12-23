import { RefusedError, UnavailableError } from "./errors.ts";

const NOT_FOUND = 404;
const REQUEST_TIMEOUT = 408;
const TOO_MANY_REQUESTS = 429;

const FIRST_PAUSE_MS = 100;
const LONGEST_PAUSE_MS = 5_000;

/** Node says with one of these codes that there was no connection, so the request has certainly not been sent. */
const NO_CONNECTION = new Set(["ECONNREFUSED", "ENOTFOUND", "EAI_AGAIN", "UND_ERR_CONNECT_TIMEOUT"]);

export interface Call {
  method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  path: string;
  /** JSON; already text, so that every attempt sends the same */
  body?: string;
  idempotencyKey?: string;
  /** true if doing it twice has the same effect as doing it once */
  repeatable: boolean;
}

export interface Answer {
  url: string;
  status: number;
  headers: Headers;
  text: string;
}

interface Failure {
  problem: string;
  /** true if the server has certainly not carried out the request */
  notDone: boolean;
  cause?: unknown;
}

export interface TransportSettings {
  addresses: readonly string[];
  apiKey: string;
  timeoutMs: number;
  retryForMs: number;
  fetch: typeof globalThis.fetch;
}

/** Sends requests, repeats them where that is safe, and moves on to the next node if one does not answer. */
export class Transport {
  readonly #settings: TransportSettings;
  /** The address that worked last. All calls share it, so a dead node costs time only once. */
  #current = 0;

  constructor(settings: TransportSettings) {
    this.#settings = settings;
  }

  /** Returns an answer with a status of 2xx, or 404 if an earlier attempt of the same call has already deleted it. */
  async send(call: Call): Promise<Answer> {
    const { addresses, retryForMs } = this.#settings;
    const name = `${call.method} ${call.path}`;
    const start = performance.now();
    // true as soon as an attempt may have been carried out although we got no proper answer
    let unclear = false;
    for (let attempt = 1; ; attempt++) {
      const position = this.#current;
      const result = await this.#exchange(call, addresses[position]!);
      const answer = "status" in result ? result : undefined;
      if (answer) {
        const { status } = answer;
        if ((status >= 200 && status < 300) || (status === NOT_FOUND && unclear && call.method === "DELETE")) {
          return answer;
        }
        if (status < 500 && status !== TOO_MANY_REQUESTS && status !== REQUEST_TIMEOUT) {
          throw refused(name, answer);
        }
      }

      const tooMany = answer?.status === TOO_MANY_REQUESTS;
      const failure: Failure = "problem" in result ? result : { problem: describe(result), notDone: tooMany };
      unclear ||= !failure.notDone;
      // the limit of messages counts for all nodes together, so another one would say the same
      const askNextNode = !tooMany && attempt % addresses.length !== 0;
      // another call may have moved on in the meantime
      if (!tooMany && this.#current === position) {
        this.#current = (position + 1) % addresses.length;
      }

      const pause = askNextNode ? 0 : retryAfter(answer) + backoff(Math.floor(attempt / addresses.length));
      const spent = performance.now() - start;
      if (!call.repeatable && !failure.notDone) {
        throw new UnavailableError(
          `${name}: ${failure.problem}; it is not repeated, because it may have been carried out`, failure);
      }
      if (spent + pause > retryForMs) {
        throw new UnavailableError(`${name}: ${failure.problem}; gave up after ${attempt} `
          + `${attempt === 1 ? "attempt" : "attempts"} in ${Math.round(spent)} ms`, failure);
      }
      await new Promise((resolve) => setTimeout(resolve, pause));
    }
  }

  async #exchange(call: Call, address: string): Promise<Answer | Failure> {
    const { apiKey, timeoutMs, fetch } = this.#settings;
    const headers: Record<string, string> = {
      Authorization: `Bearer ${apiKey}`,
      Accept: "application/json",
      "User-Agent": "signalferry-js",
    };
    if (call.body !== undefined) {
      headers["Content-Type"] = "application/json";
    }
    if (call.idempotencyKey !== undefined) {
      headers["Idempotency-Key"] = call.idempotencyKey;
    }
    const url = address + call.path;
    const signal = AbortSignal.timeout(timeoutMs);
    try {
      // A redirect is not followed: after some of them, fetch would turn a POST into a GET without a body.
      const response = await fetch(url, {
        method: call.method, headers, body: call.body ?? null, signal, redirect: "manual",
      });
      return { url, status: response.status, headers: response.headers, text: await response.text() };
    } catch (cause) {
      if (signal.aborted) {
        return { problem: `no answer within ${timeoutMs} ms`, notDone: false, cause };
      }
      return neverConnected(cause) ? { problem: "no connection", notDone: true, cause }
        : { problem: `the connection broke (${reason(cause)})`, notDone: false, cause };
    }
  }
}

/** Only what Node says clearly. Everything unknown counts as "may have been carried out". */
function neverConnected(failure: unknown): boolean {
  const cause = failure instanceof Error ? failure.cause : undefined;
  // a name with several IP addresses: one error for each of them
  const errors: unknown[] = cause instanceof AggregateError ? cause.errors : [cause];
  return errors.length > 0 && errors.every((error) => {
    const { code, syscall } = (error ?? {}) as { code?: unknown; syscall?: unknown };
    return syscall === "connect" || (typeof code === "string" && NO_CONNECTION.has(code));
  });
}

/** The error of fetch itself only says "fetch failed". */
function reason(failure: unknown): string {
  const cause = failure instanceof Error && failure.cause instanceof Error ? failure.cause : failure;
  return cause instanceof Error ? cause.message : String(cause);
}

/** Doubles from round to round. The random part keeps many clients from coming back at the same moment. */
function backoff(round: number): number {
  const longest = Math.min(LONGEST_PAUSE_MS, FIRST_PAUSE_MS * 2 ** round);
  return longest / 2 + Math.random() * (longest / 2);
}

function retryAfter(answer: Answer | undefined): number {
  const seconds = answer?.headers.get("Retry-After") ?? "";
  return /^[0-9]{1,9}$/.test(seconds) ? Number(seconds) * 1000 : 0;
}

function describe(answer: Answer): string {
  const { detail } = problem(answer);
  return answer.status + (typeof detail === "string" ? ` ${detail}` : "");
}

function refused(name: string, answer: Answer): RefusedError {
  const { errors: fields } = problem(answer);
  const errors = Object.fromEntries(Object.entries(typeof fields === "object" && fields !== null ? fields : {})
    .map(([field, error]) => [field, String(error)]));
  const details = Object.keys(errors).length > 0 ? ` ${JSON.stringify(errors)}` : "";
  return new RefusedError(`${name}: ${describe(answer)}${details}`, answer.status, errors);
}

/** The body of an error; without any fields if it comes from something else, for example a proxy. */
function problem(answer: Answer): { detail?: unknown; errors?: unknown } {
  try {
    return JSON.parse(answer.text) ?? {};
  } catch {
    return {};
  }
}
