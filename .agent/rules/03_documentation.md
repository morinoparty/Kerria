# ドキュメント

## ドキュメントの作成

- コードを記述した後に、docs/content/にmdxファイルを作成または、既存のmdxファイルに追記して、ドキュメントを作成してください。
- なお、文章の文体について、その他の部分で支持があったとしても、ドキュメントに関しては、あくまでも文章の文体で記載してください。
- 見やすくするために、iconを付けることが推奨されますが、最上位のみにしてください。 fuma docsの絵文字を利用してください
- icon には Lucide のアイコン名を指定します。新しいアイコンを使うときは `docs/src/lib/source.ts` の `icons` に追加してください（追加しないと表示されません）。

## ドキュメントの構成

- `docs/content/docs/player/` にプレイヤー向け、`docs/content/docs/(admin)/` に開発者・管理者向けのページを配置します。
- コマンドを記載する際は、Paper サーバーのコマンド (`/kerria` など) とプロキシ (Velocity) のコマンド (`/vkerria`) を明確に分けて記載してください。
- データベースのカラム例では、Kerria が採番する UUID v7 には `<UUIDV7 />`、Minecraft のプレイヤー UUID には `<MinecraftUUID name="Notch" />` を使い、どちらの UUID か分かるようにしてください。
- 図には mermaid、項目の一覧には table を積極的に使ってください。
- HOCON のコードブロックは、Shiki が HOCON に対応していないため `hcl` を指定してください。
