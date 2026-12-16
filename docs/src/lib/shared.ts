export const appName = "Kerria";
// ドキュメントはサイトのルートに置く (トップページがドキュメントの index になる)
export const docsRoute = "/";

export const gitConfig = {
    user: "morinoparty",
    repo: "Kerria",
    branch: "main",
};

// Modrinth で公開したら、プロジェクトの URL (例: https://modrinth.com/plugin/kerria) を設定する。undefined の間はリンクを表示しない
export const modrinthUrl: string | undefined = undefined;

// BASE_URL は Vite の base (例: /Kerria/<sha>/docs/、GitHub Pages のカスタムドメインなら /)。静的ファイルの URL には base を付ける
export const searchIndexUrl = `${import.meta.env.BASE_URL}api/search.json`;
export const docsIndexUrl = `${import.meta.env.BASE_URL}api/docs.json`;

// Kotlin API リファレンス (Dokka)。public/dokka からそのままコピーされるため、ルーターを通さず base 付きの URL で開く
// プレビューの配置先 (R2) はディレクトリの URL を index.html に解決しないため、index.html まで指定する
export const dokkaUrl = `${import.meta.env.BASE_URL}dokka/index.html`;

// ドキュメントの全文 (src/routes/llms-full[.]txt.ts)。base は fumadocs-ui のボタンが付けるため含めない
export const llmsFullPath = "/llms-full.txt";
