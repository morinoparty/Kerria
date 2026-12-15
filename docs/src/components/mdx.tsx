import defaultMdxComponents from "fumadocs-ui/mdx";
import type { MDXComponents } from "mdx/types";

import { CommandLine } from "./mdx/command-line";
import { CommandList } from "./mdx/command-list";
import { Mermaid } from "./mdx/mermaid";
import { MinecraftUUID } from "./mdx/minecraft-uuid";
import { Timestamp } from "./mdx/timestamp";
import { UUIDV4, UUIDV7 } from "./mdx/uuid-example";

export function getMDXComponents(components?: MDXComponents) {
    return {
        ...defaultMdxComponents,
        Mermaid,
        // Kerria のドキュメント固有のコンポーネント
        CommandLine,
        CommandList,
        MinecraftUUID,
        Timestamp,
        UUIDV4,
        UUIDV7,
        ...components,
    } satisfies MDXComponents;
}

export const useMDXComponents = getMDXComponents;

declare global {
    type MDXProvidedComponents = ReturnType<typeof getMDXComponents>;
}
