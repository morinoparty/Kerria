import { ClientOnly } from "./client-only";

/** 現在時刻をタイムゾーン付きの ISO 8601 形式 (例: 2025-01-01T12:34:56+09:00) で表示する */
export const Timestamp = () => <ClientOnly>{() => toISOStringWithTimezone(new Date())}</ClientOnly>;

function toISOStringWithTimezone(date: Date): string {
    const pad = (value: number) => String(value).padStart(2, "0");
    const offset = -date.getTimezoneOffset();
    const sign = offset >= 0 ? "+" : "-";
    const absOffset = Math.abs(offset);

    return (
        `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
        `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}` +
        `${sign}${pad(Math.floor(absOffset / 60))}:${pad(absOffset % 60)}`
    );
}
