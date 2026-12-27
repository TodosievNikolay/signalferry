/** One of your customers. */
export interface Consumer {
  /** Your own id of this customer. */
  readonly key: string;
  readonly name: string;
  readonly createdAt: Date;
}

/** The message is stored and will be delivered. */
export interface Accepted {
  /** Receivers get it as `webhook-id`. */
  readonly id: string;
  /** The number of endpoints that get the message; 0 if nobody has subscribed to this event type. */
  readonly deliveries: number;
  /** true if a message with this key was accepted before and nothing new was stored. */
  readonly replayed: boolean;
}

/** What you tell your customers about one kind of event. */
export interface EventType {
  /** For example `order.created`. */
  readonly name: string;
  readonly description: string;
  /** An invented payload, or null. */
  readonly example: unknown;
}

/**
 * - `PAUSED`: switched off by you; new messages wait.
 * - `DISABLED`: switched off by SignalFerry because the receiver is gone; new messages are not kept for it.
 * - `UNKNOWN`: the server is newer than this library and knows more.
 */
export type EndpointStatus = "ACTIVE" | "PAUSED" | "DISABLED" | "UNKNOWN";

/**
 * - `EQUALS`: one of the values is there. `NOT_EQUALS`: none of them is, which is also true if the field is missing.
 * - `GREATER_THAN`, `AT_LEAST`, `LESS_THAN` and `AT_MOST` compare numbers.
 * - `EXISTS` and `MISSING` have no values.
 */
export type ConditionOperator = "EQUALS" | "NOT_EQUALS" | "CONTAINS" | "STARTS_WITH" | "GREATER_THAN" | "AT_LEAST"
  | "LESS_THAN" | "AT_MOST" | "EXISTS" | "MISSING";

/** Something that has to be true for the content of an event, so that an endpoint gets it. */
export interface Condition {
  /**
   * Where the value is, for example `data.customer.country`. `data.items.*.sku` stands for every element of a list, and it
   * is enough if one of them fits.
   */
  readonly field: string;
  /** `UNKNOWN`: the server is newer than this library and knows more. */
  readonly operator: ConditionOperator | "UNKNOWN";
  /** One of them has to fit. */
  readonly values: readonly string[];
}

/** A URL to which a consumer gets webhooks. */
export interface Endpoint {
  readonly id: string;
  readonly url: string;
  readonly description: string;
  /** Empty means every event; `invoice.*` means every event that starts with `invoice.` */
  readonly eventTypes: readonly string[];
  /** What the content of an event has to look like; empty if it does not matter. */
  readonly conditions: readonly Condition[];
  /** Says what the body looks like, see {@link NewEndpoint}; null if events are sent as they are. */
  readonly template: unknown;
  /** The headers that every request to it carries in addition. Nobody can read their values again. */
  readonly headerNames: readonly string[];
  readonly status: EndpointStatus;
  /** Why SignalFerry has disabled the endpoint, otherwise null. */
  readonly statusReason: string | null;
  readonly health: EndpointHealth;
  readonly createdAt: Date;
  readonly updatedAt: Date;
}

export interface EndpointHealth {
  readonly consecutiveFailures: number;
  /** null if the last request was successful. */
  readonly failingSince: Date | null;
  /** Until then nothing is sent, to give a failing receiver a break; null if there is none. */
  readonly circuitOpenUntil: Date | null;
}

export interface CreatedEndpoint {
  readonly endpoint: Endpoint;
  /** Shown only once; the receiver needs it to verify the signatures. `console.log` does not print it. */
  readonly secret: string;
}

/** `UNKNOWN`: the server is newer than this library and knows more. */
export type DeliveryStatus = "PENDING" | "SUCCEEDED" | "FAILED" | "UNKNOWN";

/** One message on its way to one endpoint. */
export interface Delivery {
  readonly id: string;
  readonly messageId: string;
  readonly endpointId: string;
  readonly eventType: string;
  readonly orderingKey: string | null;
  readonly status: DeliveryStatus;
  readonly attempts: number;
  /** null when the delivery is finished, or while an earlier one with the same ordering key is not. */
  readonly nextAttemptAt: Date | null;
  /** null if the receiver has not answered. */
  readonly lastStatusCode: number | null;
  readonly lastError: string | null;
  readonly createdAt: Date;
  /** null until the delivery is finished. */
  readonly completedAt: Date | null;
}

export interface Attempt {
  readonly number: number;
  /** For example `DELIVERED`, `REJECTED` or `TIMEOUT`. */
  readonly outcome: string;
  /** null if the receiver has not answered. */
  readonly statusCode: number | null;
  readonly error: string | null;
  /** The start of the answer, or null. */
  readonly responseSnippet: string | null;
  readonly durationMs: number;
  readonly startedAt: Date;
}

/** A delivery with everything that has been tried so far. */
export interface DeliveryDetails {
  readonly delivery: Delivery;
  readonly attempts: readonly Attempt[];
}

/** The way for one of your customers into the portal, where it manages its endpoints itself. */
export interface PortalLink {
  /**
   * A secret: whoever has it can change the endpoints of the consumer, without a password. `console.log` does not print
   * it.
   */
  readonly url: string;
  /** When the link stops working; whoever is in the portal by then can stay longer. */
  readonly expiresAt: Date;
}

/** An object from an answer. The types above are promises, so every value is checked before it gets one of them. */
export class Fields {
  readonly #values: Record<string, unknown>;

  constructor(value: unknown) {
    if (typeof value !== "object" || value === null || Array.isArray(value)) {
      throw new TypeError("not an object");
    }
    this.#values = value as Record<string, unknown>;
  }

  text(name: string): string {
    return this.#required(name, this.optionalText(name));
  }

  optionalText(name: string): string | null {
    const value = this.#values[name] ?? null;
    if (value !== null && typeof value !== "string") {
      throw new TypeError(`${name} is not a text`);
    }
    return value;
  }

  number(name: string): number {
    return this.#required(name, this.optionalNumber(name));
  }

  optionalNumber(name: string): number | null {
    const value = this.#values[name] ?? null;
    if (value !== null && typeof value !== "number") {
      throw new TypeError(`${name} is not a number`);
    }
    return value;
  }

  time(name: string): Date {
    return this.#required(name, this.optionalTime(name));
  }

  optionalTime(name: string): Date | null {
    const text = this.optionalText(name);
    if (text === null) {
      return null;
    }
    const time = new Date(text);
    if (Number.isNaN(time.getTime())) {
      throw new TypeError(`${name} is not a time`);
    }
    return time;
  }

  oneOf<T extends string>(name: string, ...known: T[]): T | "UNKNOWN" {
    const text = this.text(name);
    return known.find((value) => value === text) ?? "UNKNOWN";
  }

  /** Anything, or null. */
  value(name: string): unknown {
    return this.#values[name] ?? null;
  }

  object(name: string): Fields {
    return new Fields(this.#values[name]);
  }

  objects(name: string): Fields[] {
    return this.#list(name).map((element) => new Fields(element));
  }

  texts(name: string): string[] {
    return this.#list(name).map((element) => {
      if (typeof element !== "string") {
        throw new TypeError(`${name} contains something else than text`);
      }
      return element;
    });
  }

  #list(name: string): unknown[] {
    const value = this.#values[name];
    if (!Array.isArray(value)) {
      throw new TypeError(`${name} is not a list`);
    }
    return value;
  }

  #required<T>(name: string, value: T | null): T {
    if (value === null) {
      throw new TypeError(`${name} is missing`);
    }
    return value;
  }
}

export function readConsumer(fields: Fields): Consumer {
  return { key: fields.text("key"), name: fields.text("name"), createdAt: fields.time("createdAt") };
}

export function readEventType(fields: Fields): EventType {
  return { name: fields.text("name"), description: fields.text("description"), example: fields.value("example") };
}

function readCondition(fields: Fields): Condition {
  return {
    field: fields.text("field"),
    operator: fields.oneOf("operator", "EQUALS", "NOT_EQUALS", "CONTAINS", "STARTS_WITH", "GREATER_THAN", "AT_LEAST",
      "LESS_THAN", "AT_MOST", "EXISTS", "MISSING"),
    values: fields.texts("values"),
  };
}

export function readEndpoint(fields: Fields): Endpoint {
  const health = fields.object("health");
  return {
    id: fields.text("id"),
    url: fields.text("url"),
    description: fields.text("description"),
    eventTypes: fields.texts("eventTypes"),
    // an older server knows neither these nor the headers
    conditions: fields.value("conditions") === null ? [] : fields.objects("conditions").map(readCondition),
    template: fields.value("template"),
    headerNames: fields.value("headerNames") === null ? [] : fields.texts("headerNames"),
    status: fields.oneOf("status", "ACTIVE", "PAUSED", "DISABLED"),
    statusReason: fields.optionalText("statusReason"),
    health: {
      consecutiveFailures: health.number("consecutiveFailures"),
      failingSince: health.optionalTime("failingSince"),
      circuitOpenUntil: health.optionalTime("circuitOpenUntil"),
    },
    createdAt: fields.time("createdAt"),
    updatedAt: fields.time("updatedAt"),
  };
}

export function readCreatedEndpoint(fields: Fields): CreatedEndpoint {
  return hide({ endpoint: readEndpoint(fields.object("endpoint")), secret: fields.text("secret") }, "secret");
}

export function readDelivery(fields: Fields): Delivery {
  return {
    id: fields.text("id"),
    messageId: fields.text("messageId"),
    endpointId: fields.text("endpointId"),
    eventType: fields.text("eventType"),
    orderingKey: fields.optionalText("orderingKey"),
    status: fields.oneOf("status", "PENDING", "SUCCEEDED", "FAILED"),
    attempts: fields.number("attempts"),
    nextAttemptAt: fields.optionalTime("nextAttemptAt"),
    lastStatusCode: fields.optionalNumber("lastStatusCode"),
    lastError: fields.optionalText("lastError"),
    createdAt: fields.time("createdAt"),
    completedAt: fields.optionalTime("completedAt"),
  };
}

export function readDeliveryDetails(fields: Fields): DeliveryDetails {
  return {
    delivery: readDelivery(fields.object("delivery")),
    attempts: fields.objects("attempts").map((attempt) => ({
      number: attempt.number("number"),
      outcome: attempt.text("outcome"),
      statusCode: attempt.optionalNumber("statusCode"),
      error: attempt.optionalText("error"),
      responseSnippet: attempt.optionalText("responseSnippet"),
      durationMs: attempt.number("durationMs"),
      startedAt: attempt.time("startedAt"),
    })),
  };
}

export function readPortalLink(fields: Fields): PortalLink {
  return hide({ url: fields.text("url"), expiresAt: fields.time("expiresAt") }, "url");
}

/**
 * Keeps a secret out of `console.log`, which prints objects with everything in them. It is still in the object and in
 * `JSON.stringify`, because an application may have to pass it on to its own web page.
 */
function hide<T extends object>(value: T, secret: keyof T): T {
  return Object.defineProperty(value, Symbol.for("nodejs.util.inspect.custom"), {
    value: () => ({ ...value, [secret]: "***" }),
  });
}
