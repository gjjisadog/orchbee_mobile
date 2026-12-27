import { z } from "zod";
import { Id, Dec } from "./decimal.js";
import { FrameV1, HistoryV1, ScreenV1 } from "./v1.js";
import { grid, fitsGrid, inputText, scroll, utf8 } from "./shared.js";
const style = {
  fontSp: z.number().min(10).max(24),
  theme: z.enum(["dark", "light"]),
};
const message = <T extends string, P extends z.ZodType>(type: T, payload: P) =>
  z.strictObject({
    v: z.literal(1),
    viewId: Id,
    epoch: Dec,
    seq: Dec,
    type: z.literal(type),
    payload,
  });
export const NativeToWebViewV1 = z.discriminatedUnion("type", [
  message("init", z.strictObject({ ...grid, ...style }).refine(fitsGrid)),
  message("style", z.strictObject(style)),
  message("mode", z.strictObject({ readOnly: z.boolean() })),
  message(
    "screen",
    z.strictObject({
      streamId: Id,
      screen: z.union([FrameV1, HistoryV1, ScreenV1]),
    }),
  ),
  message("reset", z.strictObject({})),
]);
export const WebViewToNativeV1 = z.discriminatedUnion("type", [
  message("ready", z.strictObject({})),
  message("rendered", z.strictObject({ streamId: Id, sequence: Dec })),
  message("grid", z.strictObject(grid).refine(fitsGrid)),
  message("input", z.strictObject({ text: inputText })),
  message("scroll", z.strictObject(scroll)),
  message("selection", z.strictObject({ text: utf8(65536) })),
]);
export const WebViewBridgeV1 = z.union([NativeToWebViewV1, WebViewToNativeV1]);
export type NativeToWebViewV1 = z.infer<typeof NativeToWebViewV1>;
export type WebViewToNativeV1 = z.infer<typeof WebViewToNativeV1>;
export type WebViewBridgeV1 = z.infer<typeof WebViewBridgeV1>;
