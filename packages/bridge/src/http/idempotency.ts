import { randomUUID } from "node:crypto";
import type { DatabaseSync } from "node:sqlite";
import { BridgeError } from "../error.js";
import { digest } from "./store.js";
import { failure } from "./audit.js";

export class Writes {
  private tail = Promise.resolve();
  private pending = new Map<string, Promise<unknown>>();
  private previews = new Map<string, { hash: string; expires: number }>();
  constructor(private db: DatabaseSync) {}
  run(
    device: string,
    key: string,
    request: unknown,
    execute: () => Promise<unknown>,
  ) {
    const id = device + ":" + key,
      hash = digest(JSON.stringify(request)),
      now = Date.now();
    if (!this.pending.size)
      this.db.prepare("DELETE FROM writes WHERE expires<=?").run(now);
    if (
      !this.db
        .prepare("INSERT OR IGNORE INTO writes VALUES(?,?,?,NULL)")
        .run(id, hash, now + 600000).changes
    ) {
      const row = this.db
        .prepare("SELECT hash,result FROM writes WHERE id=?")
        .get(id);
      if (row?.hash !== hash) throw new BridgeError("CONFLICT");
      if (!row.result) {
        const pending = this.pending.get(id);
        if (pending) return pending;
        throw new BridgeError("UNKNOWN", "unknown");
      }
      const { data, error } = JSON.parse(String(row.result));
      if (error) throw new BridgeError(error.code, error.delivery);
      return Promise.resolve(data);
    }
    const save = (result: unknown) =>
      this.db
        .prepare(
          "UPDATE writes SET result=?, expires=? WHERE id=? AND expires=?",
        )
        .run(JSON.stringify(result), Date.now() + 600000, id, now + 600000);
    // Serialize revision checks with the mutation so competing keys cannot both use a stale snapshot.
    const task = this.tail
      .then(execute)
      .then(
        (data) => {
          save({ data });
          return data;
        },
        (e) => {
          const error = failure(e);
          save({ error: { code: error.code, delivery: error.delivery } });
          throw error;
        },
      )
      .finally(() => this.pending.delete(id));
    this.tail = task.then(
      () => {},
      () => {},
    );
    this.pending.set(id, task);
    return task;
  }
  confirm(binding: unknown, confirmId?: string) {
    const hash = digest(JSON.stringify(binding)),
      now = Date.now();
    for (const [key, item] of this.previews)
      if (item.expires <= now) this.previews.delete(key);
    if (confirmId) {
      if (this.previews.get(confirmId)?.hash !== hash)
        throw new BridgeError("CONFLICT");
      this.previews.delete(confirmId);
      return confirmId;
    }
    const key = randomUUID();
    this.previews.set(key, { hash, expires: now + 30000 });
    return key;
  }
}
