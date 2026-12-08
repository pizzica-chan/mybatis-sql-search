# 改修のルール

このツールの目的は、検索、呼び出し元、影響範囲、CRUD 表、列の使われ方の表で、調べ漏れを出さないことです。ここには、これまでのレビューとリファクタリング（[REVIEWS.md](REVIEWS.md)）で、守らないと漏れや食い違いが出たことを書きます。ここに書いていない書き方はまわりの既存のコードに合わせます。

## 調べ漏れは警告か注記に出す

- 読めない書き方、1 つに決められない型や値、上限で打ち切ったものは、結果から落とすだけにせず、読み込みの警告（`MapperScanner` などが `warnings` に足す）か、画面の注記（「ここに入っていません」、API の `truncated`、`${...}` の値の `open`）に出す
- 件数の上限（`MAX_HITS`、`MAX_IMPACT_STATEMENTS` など）を足すときは、打ち切ったことが分かる値（`truncated` や全体の数）も API で返し、画面に出す
- 型が 1 つに決まらないときは、候補をすべて返すほうを選ぶ。誤った候補は画面で見て外せるが、漏れには気づけない。ただし、名指しの import がほかの型を指しているときのように、Java の規則で決まる候補は外す

## 同じ知識は 1 か所に書く

同じことを複数の場所に書くと、直すときに一部だけが変わり、場所によって結果が食い違います。次の表の知識は置き場所だけに書き、ほかの所からはそれを使います。

| 知識 | 置き場所 |
|---|---|
| ソースに書いた型の単純名を、import とパッケージから、パッケージ付きの名前にする | `javasrc.Imports`。`CompilationUnit.getImports()` を直接読まない |
| 変数と式の型の推定（宣言、`var`、`getBean(UserMapper.class)` や `<T> T bean(Class<T> type)` のような、引数に渡したクラスの型を返すメソッド、`<T> T getAopProxy(T invoker)` のような、渡した値の型を返すメソッド、`holder.new Inner()` の内部クラス） | `javasrc.Declarations`。呼び出し元の検索と呼び出しの木の両方から使う |
| enum の定数のフィールドに入る値を書いた式（`Sort.NAME.column`、`Sort.NAME.getColumn()`） | `javasrc.EnumFields`。`${...}` の値と Provider の SQL の両方から使う |
| 継承するだけで文を作るライブラリ（MyBatis-Plus など） | `javasrc.Library`。ライブラリを足すときは 1 行足す |
| MyBatis-Plus がエンティティから作るテーブル名 | 規則は `javasrc.MybatisPlusTables`、設定ファイルの読み取りは `core.MybatisPlusConfig` |
| ライブラリの型と、SQL の見つからない呼び出しの警告の文 | `core.LibraryReport` |
| 「テーブル.列」の名前を、テーブルと列に分ける（`${...}` の中の「.」では分けない） | `model.SqlAnalysis.columnDot`。画面は `app.js` の `columnDot` に同じ決まりを書く |
| 画面の「ここに入っていません」の注記で数えるもの | `search.Gaps` |
| 絞り込みの条件の名前（`table:`、`cond:` など） | `search.SearchQuery`。サーバーが画面のページに埋め込み、`app.js` は `SYNTAX` から読む。検索欄の語が条件かどうかを見分けるための名前の一覧を、`app.js` に書かない（条件ごとの表示の文言は `app.js` に書く） |
| CSV の 1 行（引用符、改行、数式として扱われる文字の対策） | `web.Csv.row` |

## 呼び出しと値を読む処理は 3 つある

Java のソースから呼び出しと `${...}` の値を読む処理は、使う所ごとに 3 つに分かれています。型の決め方や読める書き方を 1 つの処理で直したら、ほかの処理でも同じ書き方を試し、それぞれの処理を確かめるテストを書きます。

| クラス | 使う所 |
|---|---|
| `CallerFinder` | 文の呼び出し元。詳細の「呼び出し元」と、`called:` の絞り込み |
| `CallGraph` | 呼び出しの木。影響範囲と呼び出しの流れと、呼び出し元の検索で見つからなかった呼び出し |
| `VariableTracer`、`ExprEvaluator` | `${...}` に入る値。呼び出し元の式と定数から読む |

## サーバーと画面

- `WebServer` には HTTP の受け付けと API の振り分けだけを書く。JSON の組み立ては `GraphJson`（呼び出しの木と `${...}` の値）と `ImpactJson`（影響範囲）に、呼び出しの木の作り置きは `CallGraphCache` に書く
- API は `/api/` の下に足す。`WebServer` は `/api/` の下の要求を振り分ける前に、合言葉（X-Token ヘッダー）と Host を確かめる。API ごとに確かめる処理は書かない
- ファイルの中身を返す API は読み込みで読んだファイルだけを返す（README の「安全のための作り」）
- `app.js` はビルドの手順を通さずにそのまま配る。いまは ES2020 までの書き方だけを使っているので、それより新しい書き方（`Object.hasOwn`、`??=`、`Array.prototype.at` など）は使わない

## Java

- JDK 17 でビルドする（`pom.xml` の `maven.compiler.release` と CI）。Java 18 以降の書き方（switch のパターンマッチングなど）は使えない
- `Boot.java` は、古い Java で起動したときに案内を出すため、Java 8 でコンパイルする。Java 9 以降の API を使わない

## テスト

- 呼び出し元、型の決め方、`${...}` の値の読み方を変えたら、`@TempDir` に小さな Java と XML を書いて `MapperScanner.load` で読み込むテストを足す（例: `ImportPrecedenceTest`）。呼び出しの木も変わるときは、`CallGraph.build` の結果も確かめる
- SQL の展開を変えたら、実際の MyBatis で組み立てた SQL と比べるテスト（`RealMyBatisTest`、`MyBatisCompatTest`）で確かめる

## コメントと文言

- コメント、警告、画面の文言は日本語で書く。機能の呼び名は README に合わせる（SQL の一覧、呼び出し元、影響範囲、CRUD 表、列の使われ方の表）
- メソッドを足したり動かしたりしたら、ドキュメントのコメントがそのメソッドの真上にあるかを確かめる。前のメソッドのコメントが新しく足したメソッドの上に残った例がある
