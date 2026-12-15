import { v4 as uuidv4, v7 as uuidv7 } from "uuid";

import { ClientOnly } from "./client-only";

/** UUID v7 の例 (表示するたびに新しく採番する) */
export const UUIDV7 = () => <ClientOnly>{() => uuidv7()}</ClientOnly>;

/** UUID v4 の例 (表示するたびに新しく採番する) */
export const UUIDV4 = () => <ClientOnly>{() => uuidv4()}</ClientOnly>;
