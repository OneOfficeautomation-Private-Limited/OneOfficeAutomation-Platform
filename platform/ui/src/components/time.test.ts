import { expect, test } from "vitest";
import { listDay, listTime, recentTime } from "./time";

test("a list writes times one way, with the year only when it is another one, and nothing for no time", () => {
  const now = new Date(), at = new Date(now.getFullYear(), 0, 5, 9, 7), before = new Date(now.getFullYear() - 1, 11, 22, 9, 7);
  expect(listTime(at.toISOString())).toMatch(/Jan 5/);
  expect(listTime(at.toISOString())).toMatch(/9:07/);
  expect(listTime(at.toISOString())).not.toContain(String(now.getFullYear()));
  expect(listTime(before)).toContain(String(now.getFullYear() - 1));
  expect(listDay(before)).toContain(String(now.getFullYear() - 1));
  for (const f of [listTime, recentTime, listDay]) for (const none of [null, undefined, "", "not a time"]) expect(f(none)).toBe("");
});

test("a list that watches today shows only the hour for today", () => {
  const now = new Date();
  expect(recentTime(now)).not.toMatch(/[A-Z][a-z]{2} \d/);
  expect(recentTime(new Date(now.getTime() - 5 * 86_400_000))).toMatch(/\d.*:/);
});
