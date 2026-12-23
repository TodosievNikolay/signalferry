import { createServer, type IncomingHttpHeaders, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";

export interface Received {
  call: string;
  headers: IncomingHttpHeaders;
  body: string;
  atMs: number;
}

/** Gives the answers that a test has prepared, one after the other, and remembers the requests. */
export class FakeServer {
  readonly requests: Received[] = [];
  readonly #answers: ((response: ServerResponse) => void)[] = [];
  readonly #server: Server;

  private constructor() {
    this.#server = createServer(async (request, response) => {
      let body = "";
      for await (const chunk of request.setEncoding("utf8")) {
        body += chunk;
      }
      this.requests.push({ call: `${request.method} ${request.url}`, headers: request.headers, body, atMs: performance.now() });
      const answer = this.#answers.shift() ?? ((r) => r.writeHead(599).end(`no answer prepared for ${request.url}`));
      answer(response);
    });
  }

  static async start(): Promise<FakeServer> {
    const fake = new FakeServer();
    await new Promise<void>((resolve) => fake.#server.listen(0, "127.0.0.1", resolve));
    return fake;
  }

  get address(): string {
    return `http://127.0.0.1:${(this.#server.address() as AddressInfo).port}`;
  }

  answer(status: number, body: string | object = "", headers: Record<string, string> = {}): this {
    this.#answers.push((response) =>
      response.writeHead(status, headers).end(typeof body === "string" ? body : JSON.stringify(body)));
    return this;
  }

  /** The request has arrived, but the connection ends without an answer. */
  loseTheAnswer(): this {
    this.#answers.push((response) => response.socket!.destroy());
    return this;
  }

  /** Starts an answer that never ends. */
  stopInTheMiddle(): this {
    this.#answers.push((response) => response.writeHead(202, { "Content-Length": 100 }).write("{"));
    return this;
  }

  async stop(): Promise<void> {
    this.#server.closeAllConnections();
    await new Promise((resolve) => this.#server.close(resolve));
  }
}
