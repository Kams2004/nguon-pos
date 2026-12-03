import { describe, expect, it } from "vitest";
import spec from "../../../../../docs/test-vectors/reprint-code.json";
import { acceptsReprintCode, doualaDay, reprintCode } from "./reprintCode";

describe("reprint code", () => {
  it("matches the shared reference values", async () => {
    for (const v of spec.vectors) expect(await reprintCode(v.secret, v.day)).toBe(v.code);
  });

  it("changes at midnight in Douala, with half an hour of grace", async () => {
    const secret = "ab".repeat(32);
    expect(doualaDay(new Date("2026-12-04T23:10:00Z"))).toBe("2026-12-05"); // 00:10 in Douala
    expect(await acceptsReprintCode(secret, "225896", new Date("2026-12-04T14:00:00Z"))).toBe(true);
    expect(await acceptsReprintCode(secret, "663478", new Date("2026-12-04T14:00:00Z"))).toBe(false); // tomorrow's
    expect(await acceptsReprintCode(secret, "225896", new Date("2026-12-04T23:10:00Z"))).toBe(true); // grace
    expect(await acceptsReprintCode(secret, "225896", new Date("2026-12-04T23:45:00Z"))).toBe(false);
    expect(await acceptsReprintCode(secret, "22589", new Date("2026-12-04T14:00:00Z"))).toBe(false);
  });
});
