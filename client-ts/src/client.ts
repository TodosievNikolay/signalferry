import {
  type Accepted, type ConditionOperator, type Consumer, type CreatedEndpoint, type Delivery, type DeliveryDetails,
  type DeliveryStatus, type Endpoint, type EventType, Fields, type PortalLink, readConsumer, readCreatedEndpoint,
  readDelivery, readDeliveryDetails, readEndpoint, readEventType, readPortalLink,
} from "./answers.ts";
import { UnavailableError } from "./errors.ts";
import { type Answer, type Call, Transport } from "./transport.ts";

const CONSUMER = /^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$/;
const EVENT_TYPE = /^[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)*$/;
const ID = /^[0-9a-f]{8}-([0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const VISIBLE_ASCII = /^[\x21-\x7E]+$/;
/** The longest time that timers can wait. */
const MAX_TIMEOUT_MS = 2 ** 31 - 1;
const PAGE_SIZE = 100;

export interface ClientOptions {
  /**
   * For example `https://hooks.example.com`. Give several nodes of the same installation as a list: if one does not
   * answer, the client goes to the next one.
   */
  address: string | readonly string[];
  /** Belongs on your server only, never into a web page or an app. */
  apiKey: string;
  /** How long to wait for the answer to one attempt; 10 seconds by default. */
  timeoutMs?: number;
  /**
   * For how long a failed call is repeated; 30 seconds by default. No attempt starts later than that. With 0 there is
   * only one.
   */
  retryForMs?: number;
  /** Replaces the global `fetch`, for example to use a proxy. */
  fetch?: typeof globalThis.fetch;
}

/** An event for one of your customers. */
export interface Message {
  /** For example `order.created`. */
  eventType: string;
  /** An object or an array that can be written as JSON; not the finished JSON text. */
  payload: object;
  /**
   * A key that belongs to the event, for example `order-17-created`: 1 to 200 visible ASCII characters without spaces.
   * SignalFerry accepts a key once per consumer and answers later calls with the first result.
   *
   * Without it the key is random. That protects against repetitions within one call, but not if your application crashes
   * and sends the event again after the restart.
   */
  key?: string;
  /**
   * Keeps events in order. Without it they are sent at the same time and may overtake each other. An endpoint gets a
   * message only after it has accepted the previous one with the same ordering key, or after all attempts have failed.
   *
   * Use a key that is as small as possible, for example the number of the order and not of the customer: while one message
   * is repeated, the later ones with the same key wait. The order is the one in which the server has stored the messages,
   * so await `send` before you send the next message with the same key. 1 to 200 characters.
   */
  orderingKey?: string;
}

export interface EventDescription {
  /** When the event happens. */
  description?: string;
  /** An invented payload. Every customer can see it, so do not use a real one. */
  example?: object;
}

/** See {@link Condition}. */
export interface NewCondition {
  field: string;
  operator: ConditionOperator;
  /** Numbers, true and false are written as texts too. Left out for `EXISTS` and `MISSING`. */
  values?: readonly string[];
}

export interface NewEndpoint {
  url: string;
  description?: string;
  /** Which events to send to this URL, for example `order.created` or `invoice.*`; all of them if it is left out. */
  eventTypes?: readonly string[];
  /**
   * Chooses events by their content too: only those are sent for which every condition is true, for example
   * `[{ field: "data.country", operator: "EQUALS", values: ["PL", "DE"] }]`.
   */
  conditions?: readonly NewCondition[];
  /**
   * For a receiver that expects something else than the usual event: the JSON that it gets, with placeholders in its
   * texts, for example `{ text: "Order {{ data.id }} is paid" }`.
   */
  template?: object | string;
  /**
   * What every request carries in addition, for example the key that the receiver wants to see:
   * `{ Authorization: "Bearer …" }`.
   */
  headers?: Readonly<Record<string, string>>;
}

/** Everything that is not mentioned stays as it is. */
export interface EndpointChanges {
  /** Headers do not move to another URL: give their values again, or null. */
  url?: string;
  description?: string;
  /** Replaces the whole list; an empty one means every event. */
  eventTypes?: readonly string[];
  /** Replaces the whole list, see {@link NewEndpoint}; an empty one means that the content does not matter. */
  conditions?: readonly NewCondition[];
  /** See {@link NewEndpoint}. With null, events are sent as they are again. */
  template?: object | string | null;
  /** The ones that change: a value adds or replaces a header, null removes it. */
  headers?: Readonly<Record<string, string | null>>;
  /** `PAUSED`: new messages wait. `ACTIVE` also works for an endpoint that SignalFerry has disabled. */
  status?: "ACTIVE" | "PAUSED";
}

export interface PortalLinkOptions {
  /** Where your customer goes afterwards. */
  returnUrl?: string;
  /** 10 by default, at most 10080, which is seven days. */
  validMinutes?: number;
}

/** Which deliveries to list. The conditions can be combined. */
export interface DeliveryFilter {
  messageId?: string;
  endpointId?: string;
  status?: Exclude<DeliveryStatus, "UNKNOWN">;
}

/**
 * Sends webhooks through SignalFerry.
 *
 * ```ts
 * const ferry = new SignalFerryClient({ address: "https://hooks.example.com", apiKey });
 * await ferry.send("shop-42", { eventType: "order.created", payload: order, key: "order-17-created" });
 * ```
 *
 * Create one client and use it everywhere. A call fails with a {@link RefusedError} if the server says no, and with an
 * {@link UnavailableError} if there is no answer. Before that it is repeated for up to 30 seconds, but only if this
 * cannot do anything twice.
 *
 * Methods that return an `AsyncIterable` load page after page while you read it with `for await`, newest first.
 */
export class SignalFerryClient {
  readonly #transport: Transport;

  constructor(options: ClientOptions) {
    const { address, timeoutMs = 10_000, retryForMs = 30_000 } = options;
    // A key from a file often has a line break at the end. One from the environment can be missing.
    const apiKey = String(options.apiKey ?? "").trim();
    if (!VISIBLE_ASCII.test(apiKey)) {
      throw new TypeError("this is not an API key");
    }
    const addresses = (typeof address === "string" ? [address] : [...address]).map(checkAddress);
    if (addresses.length === 0) {
      throw new TypeError("an address is missing");
    }
    if (!Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > MAX_TIMEOUT_MS) {
      throw new RangeError(`timeoutMs must be a whole number from 1 to ${MAX_TIMEOUT_MS}`);
    }
    if (!(retryForMs >= 0)) {
      throw new RangeError("retryForMs must be 0 or more");
    }
    this.#transport = new Transport({
      addresses, apiKey, timeoutMs, retryForMs,
      // looked up for every call, so that tools which replace the global fetch later still work
      fetch: options.fetch ?? ((input, init) => globalThis.fetch(input, init)),
    });
  }

  /**
   * Hands over a message. When the promise is fulfilled, the message is stored and will be delivered, even if the server
   * crashes a moment later.
   *
   * @param consumer the key of the customer who gets the message
   */
  async send(consumer: string, message: Message): Promise<Accepted> {
    const { eventType, payload, key = crypto.randomUUID(), orderingKey } = message;
    if (typeof payload !== "object" || payload === null) {
      // JSON.stringify by the caller would arrive as one long string, and nobody would notice before the customer
      throw new TypeError("the payload must be an object or an array, not finished JSON text or a single value");
    }
    if (key.length > 200 || !VISIBLE_ASCII.test(key)) {
      throw new TypeError("a key has 1 to 200 visible ASCII characters without spaces");
    }
    if (orderingKey !== undefined && (orderingKey.length === 0 || orderingKey.length > 200)) {
      throw new TypeError("an ordering key has 1 to 200 characters");
    }
    const answer = await this.#transport.send({
      method: "POST", path: `${consumerPath(consumer)}/messages`,
      body: JSON.stringify({ eventType, payload, orderingKey }),
      idempotencyKey: key, repeatable: true,
    });
    return read(answer, (fields) => ({
      id: fields.text("id"),
      deliveries: fields.number("deliveries"),
      replayed: answer.headers.get("Idempotent-Replayed") === "true",
    }));
  }

  /** Creates a consumer, or changes the name if there is one with this key. */
  async putConsumer(key: string, name: string): Promise<Consumer> {
    return this.#call({ method: "PUT", path: consumerPath(key), repeatable: true }, readConsumer, { name });
  }

  async consumer(key: string): Promise<Consumer> {
    return this.#get(consumerPath(key), readConsumer);
  }

  consumers(): AsyncIterable<Consumer> {
    return this.#pages("/v1/consumers", {}, readConsumer);
  }

  /** Deletes a consumer with all endpoints, messages and deliveries. */
  async deleteConsumer(key: string): Promise<void> {
    await this.#delete(consumerPath(key));
  }

  /**
   * Lets a customer into the portal. Check first that the person who asks for it may do this for the customer. Then
   * create a link and redirect to it.
   */
  async createPortalLink(consumer: string, options: PortalLinkOptions = {}): Promise<PortalLink> {
    const { returnUrl, validMinutes = 10 } = options;
    // a second link does no harm: nobody ever gets to know the first one
    return this.#call({ method: "POST", path: `${consumerPath(consumer)}/portal-links`, repeatable: true },
      readPortalLink, { validMinutes, returnUrl });
  }

  /**
   * Ends all links of a customer and signs everybody out who came in through one, for example after an account was
   * stolen.
   */
  async endPortalAccess(consumer: string): Promise<void> {
    await this.#delete(`${consumerPath(consumer)}/portal-links`);
  }

  /**
   * Describes an event for your customers, who see the list in the portal and choose from it. Your application can do
   * this every time it starts. It has no influence on what is delivered: events without a description arrive as well.
   *
   * @param name for example `order.created`
   */
  async putEventType(name: string, event: EventDescription = {}): Promise<EventType> {
    const { description, example } = event;
    return this.#call({ method: "PUT", path: eventTypePath(name), repeatable: true }, readEventType,
      { description, example });
  }

  /** Sorted by name. */
  eventTypes(): AsyncIterable<EventType> {
    return this.#pages("/v1/event-types", {}, readEventType);
  }

  /** Removes only the description: endpoints that have chosen this event still get it. */
  async deleteEventType(name: string): Promise<void> {
    await this.#delete(eventTypePath(name));
  }

  async createEndpoint(consumer: string, endpoint: NewEndpoint): Promise<CreatedEndpoint> {
    const { url, description, eventTypes, conditions, template, headers } = endpoint;
    return this.#call({ method: "POST", path: `${consumerPath(consumer)}/endpoints`, repeatable: false },
      readCreatedEndpoint, { url, description, eventTypes, conditions, template, headers });
  }

  async endpoint(consumer: string, id: string): Promise<Endpoint> {
    return this.#get(endpointPath(consumer, id), readEndpoint);
  }

  endpoints(consumer: string): AsyncIterable<Endpoint> {
    return this.#pages(`${consumerPath(consumer)}/endpoints`, {}, readEndpoint);
  }

  async updateEndpoint(consumer: string, id: string, changes: EndpointChanges): Promise<Endpoint> {
    const { url, description, eventTypes, conditions, template, headers, status } = changes;
    return this.#call({ method: "PATCH", path: endpointPath(consumer, id), repeatable: true }, readEndpoint,
      { url, description, eventTypes, conditions, template, headers, status });
  }

  async deleteEndpoint(consumer: string, id: string): Promise<void> {
    await this.#delete(endpointPath(consumer, id));
  }

  /**
   * Creates a new signing secret and returns it. It is shown only once.
   *
   * @param overlapHours for how long requests are signed with the old secret too, 0 to 168
   */
  async rotateSecret(consumer: string, id: string, overlapHours: number): Promise<string> {
    return this.#call({ method: "POST", path: `${endpointPath(consumer, id)}/rotate-secret`, repeatable: false },
      (fields) => fields.text("secret"), { overlapHours });
  }

  /**
   * Sends a test to this endpoint only. The body of a test contains `"test": true`.
   *
   * @param eventType the event whose example is sent, see {@link putEventType}; otherwise it is a short event of the type
   *   `signalferry.test`
   * @returns the id of the delivery, see {@link delivery}
   */
  async sendTest(consumer: string, id: string, eventType?: string): Promise<string> {
    return this.#call({ method: "POST", path: `${endpointPath(consumer, id)}/test`, repeatable: false },
      (fields) => fields.text("deliveryId"), { eventType });
  }

  deliveries(filter: DeliveryFilter = {}): AsyncIterable<Delivery> {
    const { messageId, endpointId, status } = filter;
    return this.#pages("/v1/deliveries", {
      messageId: messageId && checkId(messageId), endpointId: endpointId && checkId(endpointId), status,
    }, readDelivery);
  }

  async delivery(id: string): Promise<DeliveryDetails> {
    return this.#get(`/v1/deliveries/${checkId(id)}`, readDeliveryDetails);
  }

  /** Sends a delivery again, also one that has succeeded. The receiver gets the same `webhook-id`. */
  async retryDelivery(id: string): Promise<Delivery> {
    return this.#call({ method: "POST", path: `/v1/deliveries/${checkId(id)}/retry`, repeatable: false }, readDelivery);
  }

  /** Gives a delivery up that has not succeeded yet, so the next message with the same `orderingKey` can be sent. */
  async skipDelivery(id: string): Promise<Delivery> {
    return this.#call({ method: "POST", path: `/v1/deliveries/${checkId(id)}/skip`, repeatable: false }, readDelivery);
  }

  /**
   * Sends everything again that has failed for good, for example after an outage of the receiver.
   *
   * @param since only messages that were created at that time or later
   * @returns the number of deliveries
   */
  async replayFailed(consumer: string, endpointId: string, since: Date): Promise<number> {
    return this.#call({ method: "POST", path: `${endpointPath(consumer, endpointId)}/replay-failed`, repeatable: false },
      (fields) => fields.number("replayed"), { since: since.toISOString() });
  }

  async #call<T>(call: Omit<Call, "body">, reader: (fields: Fields) => T, body?: object): Promise<T> {
    return read(await this.#transport.send(body ? { ...call, body: JSON.stringify(body) } : call), reader);
  }

  async #get<T>(path: string, reader: (fields: Fields) => T): Promise<T> {
    return this.#call({ method: "GET", path, repeatable: true }, reader);
  }

  async #delete(path: string): Promise<void> {
    await this.#transport.send({ method: "DELETE", path, repeatable: true });
  }

  async *#pages<T>(path: string, conditions: Record<string, string | undefined>, reader: (fields: Fields) => T):
    AsyncGenerator<T, void, undefined> {
    const query = new URLSearchParams({ limit: String(PAGE_SIZE) });
    for (const [name, value] of Object.entries(conditions)) {
      if (value !== undefined) {
        query.set(name, value);
      }
    }
    for (let cursor: string | null = ""; cursor !== null;) {
      const page: { data: T[]; nextCursor: string | null } = await this.#get(`${path}?${query}`, (fields) => ({
        data: fields.objects("data").map(reader), nextCursor: fields.optionalText("nextCursor"),
      }));
      yield* page.data;
      cursor = page.nextCursor;
      query.set("cursor", cursor ?? "");
    }
  }
}

function read<T>(answer: Answer, reader: (fields: Fields) => T): T {
  try {
    return reader(new Fields(JSON.parse(answer.text)));
  } catch (cause) {
    throw new UnavailableError(`${answer.url} does not answer like SignalFerry; is the address right?`, { cause });
  }
}

function checkAddress(address: string): string {
  const url = URL.canParse(address) ? new URL(address) : undefined;
  if (!url || !/^https?:\/\/[^/]/i.test(address) || address.includes("?") || address.includes("#")) {
    throw new TypeError(`an address looks like https://hooks.example.com, not ${address}`);
  }
  if (url.username || url.password) {
    // fetch would refuse it with every call; the address itself may be a secret here
    throw new TypeError("an address must not contain a user name or a password");
  }
  return url.href.replace(/\/+$/, "");
}

/** Checked here because it becomes a part of the URL, where `..` or a slash would lead somewhere else. */
function consumerPath(key: string): string {
  if (!CONSUMER.test(key)) {
    throw new TypeError("a consumer key has 1 to 100 letters, digits, dots, dashes or underscores "
      + "and starts with a letter or a digit");
  }
  return `/v1/consumers/${key}`;
}

function eventTypePath(name: string): string {
  if (!EVENT_TYPE.test(name)) {
    throw new TypeError("an event type looks like order.created");
  }
  return `/v1/event-types/${name}`;
}

function endpointPath(consumer: string, id: string): string {
  return `${consumerPath(consumer)}/endpoints/${checkId(id)}`;
}

function checkId(id: string): string {
  if (!ID.test(id)) {
    throw new TypeError("an id looks like 0198c5a0-0000-7000-8000-000000000001");
  }
  return id;
}
