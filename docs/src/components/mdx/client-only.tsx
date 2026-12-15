import { useSyncExternalStore, type ReactNode } from "react";

const subscribe = () => () => {};

/**
 * 子要素をブラウザでだけ描画する
 *
 * 乱数や現在時刻のように、プリレンダーとブラウザで値が変わるものに使う (そのまま描画するとハイドレーションに失敗する)
 */
export function ClientOnly({ children }: { children: () => ReactNode }) {
    // サーバーとハイドレーション中は false
    const isClient = useSyncExternalStore(
        subscribe,
        () => true,
        () => false,
    );

    return isClient ? children() : null;
}
