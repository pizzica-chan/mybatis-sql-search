# レビューの記録

## 2026-12-03 全体のレビューとデバッグ

- 観点: 技術的な正しさ（MyBatis 3.5.14 が組み立てる SQL との突き合わせ）、壊れた入力への強さ、日本語の表記、横展開
- 範囲: `src/main` の全体、`src/dist` の bat、`build.bat`、`README.md`、`src/test`。MyBatis 3.5.14 で実際に SQL を組み立てる比較用のプログラムを別に作り、mapper XML とアノテーションと Provider の 53 文で突き合わせた。画面は警告の一覧だけを確かめた（`app.js` と `app.css` の作りは対象外）。大きなプロジェクトでの速度と、JSqlParser の中の動きは対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 13 件。12 件を直した（76008c9）。1 件は直さない（理由: `<trim>` の取り除きで先頭のコメントを読み飛ばすのは、条件をコメントで残した SQL を正しく扱うためで、コメントの無い SQL の結果は MyBatis と同じ）
  - `<set>` が先頭のカンマを取り除かなかった
  - `<script>` の中の `<include>` は MyBatis では使えないのに、使えると書いていた。警告と注意を出すようにし、README を直した
  - 入れ子の include を参照元の `<sql>` の namespace でも探していた。MyBatis では見つからずエラーになるので、警告を出すようにした
  - 1 つの文やファイルで例外が起きると、読み込みの全体が止まった
  - Provider の `method` を省いたときに、MyBatis が探さない名前のメソッドを、利用者に知らせないまま使っていた。注意を出すようにした
  - Provider で `String.join` に `List.of` などで並べた値を渡すと、値が空になった
  - `new StringBuilder().append(...).append(...)` のように変数に入れずにつなげた append を読めなかった
  - `append(文字列, 開始, 終了)` で、文字列ではなく終了の位置を足していた
  - 構文解析に失敗した分岐の途中までのテーブルと列が、結果に混ざることがあった
  - `JAVA_HOME` が JDK 8 を指していると、`build.bat` のテストが失敗した
  - 警告の一覧の説明が新しい種類の警告を含んでいなかった
  - ファイルによって改行が LF と CRLF で混ざっていた（bat は CRLF、それ以外は LF にそろえた）

## 2026-12-04 前回の変更のセルフレビューとデバッグ

- 観点: 技術的な正しさ、大きなデータでの速度とメモリ、日本語の表記、横展開
- 範囲: コミット 84810d9 の変更（`CallerFinder`、CSV の出力、`SqlResolver`、`MapperScanner`、`app.js`、`README.md`、テスト）。Java のファイル 3,000 個（呼び出し 60,000 か所）を生成して、CLI と画面で読み込んだ。画面は呼び出し元、CRUD の表の注記、CSV の出力を確かめた。CSV を Excel で開いたときの動き、`called:` 以外の検索の書き方、前回のレビューで見た部分は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 8 件。7 件を直した（この記録と同じコミット）。1 件は直さない（理由: `UserMapper.find()` のように型の名前で static のメソッドを呼ぶコードを、mapper の呼び出しとして数えることがある。数えるのは、mapper と同じ名前のクラスの、文の id と同じ名前のメソッドを呼んだときだけで、そうしたコードはまれと考えた。数えた文は `called:no` に出なくなる）
  - Java のファイルが多いと、呼び出し元を探すときにメモリが足りなくなった（3,000 ファイルで `-Xmx256m` が不足）。構文木と文字列を残さずに 1 ファイルずつ読むようにし、`-Xmx128m` で読み込めるようにした
  - mapper と同じ名前のほかのクラス（MapStruct の `UserMapper` など）を import したファイルの呼び出しを、mapper の呼び出しとして数えていた
  - `userMapper::findById` のようなメソッド参照を見つけられなかった
  - `var m = ctx.getBean(UserMapper.class)` のように `getBean` で受け取った変数の呼び出しを見つけられなかった
  - 画面に渡す検索結果のデータに、画面で使っていない呼び出し元の数が入っていた
  - 呼び出し元の説明（画面のツールチップと README）が、エディタを設定していなくても行を開くように読めた
  - CRUD の表の「構文解析できなかった文」の数に SQL が空の文が入らず、「その文を見る」で出る `parse:ng` の件数と合わなかった。数え方を `parse:ng` と同じにし、注記を直した

## 2026-12-04 MyBatis の書き方の組み合わせのチェック

- 観点: 技術的な正しさ（MyBatis 3.5.14 が組み立てる SQL との突き合わせ）、要素の組み合わせ、便利な要素を使わない書き方
- 範囲: `SqlResolver`、`XmlLoader`、`SqlBuilderRenderer`、`ExprEvaluator`、`CallerFinder`。テストの依存に入れた MyBatis 3.5.14 と、mapper XML の 57 文（where・set・trim・foreach・choose・include・bind の組み合わせ、`<where>` の代わりに `<trim>` や `WHERE 1=1` を使う書き方、CDATA、DTD の実体参照、mybatis-config.xml の値を使う属性）と、アノテーションと Provider の 20 文で突き合わせた。choose を使わずに、同時には真にならない if を並べた 8 文は、構文解析の結果を確かめた。Java のファイル 3,000 個で、読み込みの時間とメモリを確かめた。XML 以外の lang（Velocity、Thymeleaf など）、iBATIS 2 の sqlMap、MyBatis Dynamic SQL、MyBatis-Plus などのライブラリが組み立てる SQL は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 11 件。10 件を直した（この記録と同じコミット）。1 件は直さない（理由: Provider の三項演算子は、実行時の条件が分からないので、条件が成り立つ側の値だけを使う。README の「Provider の SQL の推定」に書いた）
  - include の `<property>` の `${...}` を、参照先の中の要素の属性（`<trim prefix="${kw}">`、`<foreach open="${open}">` など）で置き換えていなかった
  - MyBatis は `<where>`、`<set>`、`<trim>` の中の部品を空白を入れずにつなげるので、`<if test="a">x = 1</if><if test="b">AND y = 2</if>` は `x = 1AND y = 2` になる。この SQL を、空白を入れた正しい SQL として表示していた。MyBatis と同じに展開して、警告するようにした
  - `AND(` のように後ろに空白の無い `AND` は `<where>` で取り除かれないのに、知らせていなかった。警告するようにした
  - CDATA と前後のテキストを 1 つにつないでいた。MyBatis と同じく別の部品にして、間に空白を入れるようにした
  - choose を使わずに、同時には真にならない if（`sort == 'asc'` と `sort == 'desc'` など）を並べた文で、構文解析に失敗したり、`FROM a_items b_items` の `b_items` を別名と読んでテーブルを見落としたりした。if を 1 つずつ選んで構文解析するようにした
  - Provider で、副問い合わせを別の `new SQL()` で組み立てると、その SELECT と FROM が外側の SQL に混ざった
  - Provider で、同じクラスのメソッドに渡した値（`build("t2")` の `"t2"`）を使わず、`${table}` と表示していた
  - Provider の `StringJoiner` を読めなかった
  - Provider で、SQL ビルダーを引数に渡したメソッドの中で足した条件が抜けた
  - mapper インターフェースを継承したインターフェース（`UserMapper extends BaseMapper<User>`）からの呼び出しを、継承元の文の呼び出し元に数えていなかった

## 2026-12-04 ファイルの一覧とツールチップのセルフレビューとデバッグ

- 観点: 技術的な正しさ、キーボードでの操作、日本語の表記、横展開
- 範囲: コミット 898a006 のうち、ファイルの一覧、ファイル全体の表示、ツールチップ、「条件を組み立てる」、`file:` の条件の変更（`WebServer`、`SearchQuery`、`app.js`、`index.html`、`app.css`、`README.md`）。画面はテスト用の mapper（31 文）で、キー操作、`file:` の条件、一覧の非表示、ダークモードの見た目を確かめた。同じコミットの MyBatis の書き方の組み合わせのチェックの変更（前の節で確かめた部分）と、大きなプロジェクトでの速度は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 10 件。9 件を直した（この記録と同じコミット）。1 件は直さない（理由: 読み込んだあとにディスクのファイルを書き換えると、「ファイル全体」で文の行の位置がずれる。「読み込み」の説明に、ファイルを変えたら読み込み直すように書いてある）
  - `file:` の条件で、文を 1 つ調べるたびに `*` の正規表現を作り直していた。条件を読んだときに 1 回だけ作るようにした
  - `SearchQuery` で、テーブル名の正規化の説明のコメントが、`filePath` の上に移っていた
  - ファイルの一覧を隠していても、検索のたびにファイルごとの件数を取っていた。表示したときに取るようにした
  - ファイルの一覧の行がすべて Tab で止まり、矢印キーで移れなかった。Tab で止まるのを 1 行にし、↑ ↓ → ← と Enter で操作できるようにした
  - 行の「絞り込む」で Enter を押すと、ボタンではなく、行のほうの動作（フォルダの開け閉め、ファイルの表示）をしていた
  - ファイル名で絞り込んでいるあいだにフォルダを押すと、見た目は変わらないのに閉じた状態を記録し、絞り込みをやめるとそのフォルダが閉じていた
  - 「ファイル全体」でファイルを取れなかったときに、「ソースをコピー」が前に表示したほかのファイルの中身をコピーした
  - ツールチップで、描き直しのときに `title` を空にしても、前の説明が残った
  - ファイルの一覧の件数の説明に `title` を使っていて、ほかのツールチップと出し方がそろっていなかった

## 2026-12-04 影響範囲のセルフレビュー

- 観点: 技術的な正しさ、日本語の表記、横展開
- 範囲: 影響範囲の追加のうち、`CallGraph`、`Impact`、`Declarations`、`CallerFinder` の変更、`WebServer` の `/api/impact` と影響範囲の CSV とメソッドを開く処理、`app.js` の影響範囲、`README.md` の「影響範囲」。画面はテスト用の影響範囲のプロジェクトで、入口の一覧、文から呼び出し元へのツリー、Markdown、CSV を確かめた。`index.html` と `app.css` は前回の画面確認のままで読み直していない。大きなプロジェクトでの速度は測り直していない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 8 件。8 件を直した（この記録と同じコミット）
  - `new` によるコンストラクターの呼び出しと `this(...)`、`super(...)` をたどらず、コンストラクターの中で文を呼ぶと「呼び出し元が見つからないメソッド」になった
  - ほかのメソッドから書いた `super.m()` を、子クラスで上書きした `m()` の呼び出しにも数えていた
  - 経路の数が上限（5,000 本）を超えたあとの文や、メソッドの外からだけ呼ばれる文を、「呼び出し元が見つからない文」に入れていた。呼び出し元が無い文だけを入れ、CSV では呼び出し元があって経路が無い文を「入口までたどれなかった文」として分けた
  - 経路の数の上限で打ち切った文に、打ち切ったことを記録していなかった
  - 深さの上限に来ても入口ならたどり続け、表示する経路の途中が切れることがあった
  - 打ち切ったときの案内が深さの上限だけを書き、メソッドの数と経路の数の上限を書いていなかった
  - Markdown に書く検索の条件を、結果が届いたときの検索欄から取っていた。待つあいだに書き換えると、調べた条件と違う条件を書いた
  - CSV の先頭の BOM を、見えない文字のまま書いていた。ほかの CSV と同じく `\uFEFF` と書いた

## 2026-12-04 継承とインターフェースの扱いのデバッグ

- 観点: 技術的な正しさ（継承とインターフェースをまたぐ呼び出し）、横展開（文の詳細の「呼び出し元」と影響範囲）
- 範囲: `CallGraph`、`CallerFinder`、`README.md` の「呼び出し元」と「影響範囲」。テスト用の影響範囲のプロジェクトに、親クラスで実装してインターフェースは子クラスで実装する形、共通のコントローラーを継承する形、親クラスのフィールドを型と違う名前で使う形を足して確かめた。総称型の型引数で宣言したフィールド（`M mapper`）と、DI の設定で差し替えた実装は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 3 件。3 件を直した（この記録と同じコミット）
  - 影響範囲: `class ItemService extends AbstractCrudService implements CrudService` のとき、`CrudService` の変数からの呼び出しを、`AbstractCrudService` のメソッドの呼び出しに数えていなかった
  - 影響範囲: 共通のコントローラーの抽象クラスに書いたマッピングを、継承したコントローラーの `@RequestMapping` のパスを付けずに表示していた（`GET /{id}`）
  - 呼び出し元: 親クラスで宣言した mapper のフィールドを、型と違う名前（`repo`）で使う呼び出しを見つけられなかった。子クラスのファイルに mapper の名前が出てこないと、そのファイルを調べていなかった

## 2026-12-04 OSS を参考にした呼び出しの追跡の変更のセルフレビュー

- 観点: 技術的な正しさ（Spring の注入の選び方、継承とインターフェースの default メソッド）、日本語の表記、横展開
- 範囲: OSS を参考にして変えた `CallGraph`（Spring の Bean の選び方、`new` で作ったクラス、Runnable などの `run()`、「実装 N 個」の印）、`Declarations`、`WebServer` の経路の文字列、`app.js` の印、`README.md` の「影響範囲」。画面はテスト用の影響範囲のプロジェクトで「実装 N 個」の印を確かめた。3,600 ファイルのプロジェクトで、呼び出しの木を作るのに 4.9 秒、1,000 文の影響範囲に 0.25 秒かかった。XML で登録した Bean、AOP、総称型の型引数で宣言したフィールドは対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）。直した処理を元に戻すとテストが失敗することを、指摘ごとに確かめた
  - Bean ではないクラスのフィールドや、static のフィールド、初期値を書いたフィールドにも Spring の Bean の選び方を当てていた。普通のクラスのフィールドから、Bean ではない実装（テスト用の偽物など）への呼び出しを数えなかった
  - 名前を書かない `@Resource` で、フィールドの名前の Bean が無いとき、型で選ばずに Bean ではない実装まで数えていた。フィールドに付けた `@Named` を読んでいなかった
  - `@Bean` のメソッドの中で `new` したクラスを、返さないもの（コンストラクターの引数に渡すものなど）まで Bean にしていた
  - 親クラスのメソッドとインターフェースの default メソッドが両方あるクラスで、default メソッドが動くものとして数えていた。「実装 N 個」の数が多くなり、default メソッドにも呼び出し元が付いた

## 2026-12-04 呼び出しの木の変数の型と Spring の Bean の選び方のデバッグ

- 観点: 技術的な正しさ（変数の型の決め方、Spring の Bean の選び方、default メソッド）、横展開（文の詳細の「呼び出し元」と影響範囲）
- 範囲: `CallGraph`、`Declarations`、`README.md` の「影響範囲」。テスト用のプロジェクト（`src/test/resources/callgraph`）に、代入し直す変数、型を書かないラムダの引数、コンストラクターで受け取るフィールド、`@Bean` のメソッドの `@Primary` と `@Qualifier`、default メソッドを持つインターフェースの継承を書いて確かめた。3,600 ファイルのプロジェクトで、呼び出しの木を作るのに 4.5 秒、1,000 文の影響範囲に 0.24 秒かかった。型引数の無い変数のラムダや、`map(...)` で要素の型が変わった式のラムダ、同じクラスを複数の `@Bean` のメソッドで作る形は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 5 件。5 件を直した（この記録と同じコミット）
  - `new` で作ったあとに別のクラスを代入する変数（ローカル変数とフィールド）を、`new` のクラスだけとして扱っていた。代入したほうのクラスへの呼び出しが抜けた
  - 型を書かないラムダの引数（`notifiers.forEach(n -> n.send())`）からの呼び出しを、まったくたどっていなかった。文の詳細の「呼び出し元」でも、この形の mapper の呼び出しは見つからなかった
  - コンストラクターの引数を別の名前のフィールドに代入するとき、引数の `@Qualifier` と引数の名前を Bean を選ぶのに使っていなかった
  - `@Bean` のメソッドに付けた `@Primary` と `@Qualifier` を読んでいなかった
  - `A` と `B extends A` の両方を実装するクラスで、`B` の default メソッドではなく `A` の default メソッドが動くものとしていた

## 2026-12-04 resultMap のネストした select と戻り値からの呼び出しの変更のセルフレビュー

- 観点: 技術的な正しさ（MyBatis のネストした select の書き方、戻り値の型の決め方）、日本語の表記、横展開（文の詳細の「呼び出し元」と影響範囲）
- 範囲: 前の変更で足した `NestedSelects`、`CallerFinder` の戻り値の型、`CallGraph` の戻り値からの呼び出しと `TransactionCallback`、`README.md` の「呼び出し元」と「影響範囲」。`Impact`、`WebServer`、`app.js` の印の表示は読み直したが、画面は前の変更のときの確認だけで、今回は開いていない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）。直した処理を元に戻すとテストが失敗することを、指摘ごとに確かめた
  - 文の詳細の「呼び出し元」で、同じクラスに `<T> T getMapper(Class<T> type)` を書いたときの `getMapper(UserMapper.class).findById(id)` を見つけられなくなっていた。メソッドの戻り値の型（`T`）を、引数の `UserMapper.class` より先に使っていた
  - `<constructor>` の `<arg select="...">` と `<idArg>`、Java の `@Arg(select = ...)` に書いた select を読んでいなかった
  - Java の `@Results(id = "...")` で名前を付けた resultMap を、ほかのメソッドの `@ResultMap` から使う文をたどっていなかった
  - README に、Markdown と CSV の経路の「最後に」resultMap の印を書くとあったが、実際は印のあとに文が続く

## 2026-12-04 resultMap のネストした select の修正のセルフレビュー

- 観点: 技術的な正しさ（MyBatis のアノテーションの書き方）、横展開（コマンドラインの出力）、使っていないコード
- 範囲: 直前のセルフレビューで直した `NestedSelects` と `CallerFinder`、`CallGraph` の戻り値からの呼び出し、`Cli` の呼び出し元の出力、`README.md` の「呼び出し元」。画面は表示を変えていないので開いていない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）。1 件目と 2 件目は直した処理を元に戻すとテストが失敗することを確かめた。3 件目は `cli.bat` を実行して出力を確かめた
  - Java の `@One(resultMap = ...)`、`@Many(resultMap = ...)`、`@Arg(resultMap = ...)` で使う resultMap の中の select をたどっていなかった
  - `@Results(value = {...}, id = "...")` のように id を value のあとに書いた resultMap を、名前の付いた resultMap として読んでいなかった
  - コマンドライン（`cli.bat`）の「呼び出し元」に、ネストした select で実行する文の呼び出し元を、コードが直接呼んでいるように出していた。画面と同じく「→ コードが呼ぶ文の id（resultMap）」を添えるようにした
  - `NestedSelects` に、値を入れるだけで使っていない Map が残っていた

## 2026-12-04 ネストした select と影響範囲の経路のセルフレビュー

- 観点: 技術的な正しさ、横展開（文の詳細の「呼び出し元」、影響範囲、CSV、コマンドラインの出力）
- 範囲: `NestedSelects`、`Impact` の経路の起点、`SqlStatement`、`WebServer` の CSV と呼び出し元の JSON、`app.js` の呼び出し元の表示、`Cli`。resultMap が自分自身の文を select に書く形（木の構造を読む文）も読んだ。画面は表示を変えていないので開いていない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 2 件。2 件を直した（この記録と同じコミット）。1 件目は直した処理を元に戻すとテストが失敗することを確かめた
  - 影響範囲で、ネストした select で実行される文の経路に、呼び出しの木だけが見つける呼び出し（親クラスのメソッドが返す mapper からの呼び出しなど）を入れていなかった。resultMap を使う文には経路が出るのに、select に書いた文には出なかった
  - ネストした select で足した呼び出し元の並び順が、文の id を入れた集合の順で決まっていた。直接の呼び出し元のあとに、ファイルと行の順に並べるようにした

## 2026-12-04 MyBatis の書き方の幅への対応の確認

- 観点: 技術的な正しさ（省略できる属性、属性の順、書き方の違いを、実際の MyBatis 3.5.14 と同じに読むか）、横展開（mapper XML、アノテーション、Provider）
- 範囲: mapper XML の 17 通りの書き方を実際の MyBatis で組み立てて比べた（属性を省いた `<trim>` と `<foreach>`、属性の順を変えた `<foreach>`、`#{ids[${i}]}`、`order` を省いた `<selectKey>` と `order="AFTER"`、namespace を付けた refid、単一引用符の test、`<where>` の中のコメント、`<foreach>` の中の `<include>`、小文字の `and` / `or`、`#{...}` の属性の書き方、`&#13;` の改行、databaseId ごとの `<sql>` など）。アノテーションは 15 のメソッド（databaseId で分かれる文を数えると 17 の文）で、`value =` の書き方、パッケージ付きの名前、繰り返しと `.List` の databaseId、文字列のエスケープ、テキストブロックの `\` と `\s`、static import、入れ子のインターフェースと親インターフェースの定数、数の定数、`ProviderMethodResolver`、`provideSql`、親クラスの Provider のメソッド）を確かめた。if の test の書き方は既存のテストで確かめてあるので、今回は読み直しだけにした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 2 件。2 件を直した（この記録と同じコミット）。直した処理を元に戻すとテストが失敗することを確かめた
  - Provider のメソッドを親クラスに書いたとき、メソッドが見つからず SQL が空になっていた。MyBatis は親クラスから受け継いだ public メソッドも探す
  - namespace の無い mapper XML を、警告せずに読み込んでいた。MyBatis では読み込みでエラーになる

## 2026-12-06 右クリックのメニュー、画面の案内、ファイルの一覧、並べ方と大きく表示のセルフレビュー

- 観点: 技術的な正しさ、日本語の表記、横展開
- 範囲: コミット f19767d の差分（`src/main/resources/web/` の app.js・app.css・index.html、`WebServer.java`・`MapperScanner.java`・`LoadResult.java`、`WebServerTest.java`、`README.md`）。画面は開発用に起動したアプリで、右クリックのメニュー、Shift+F10、大きく表示、上下の並べ方、CRUD 表と列の使われ方の表を操作して確かめた。同じコミットに入れた stop.bat、列の検索（`SELECT *`）、ソースのタブは、作ったときに確かめたので、今回は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 7 件。7 件を直した（この記録と同じコミット）。あわせて、利用者の提案で一覧のタブの名前を「文の一覧」から「SQL の一覧」に変えた
  - 大きく表示しているあいだ、お知らせ（「ファイルを開きました」など）が手前のダイアログの裏に出て見えなかった
  - 大きく表示しているあいだに、右クリックのメニューで CRUD 表や列の使われ方の表に切り替えても、ダイアログが閉じず、切り替えた表が見えなかった
  - 大きく表示しているあいだに Ctrl+K を押しても、裏の検索欄に移れなかった
  - マウスが画面の外に出ても、画面の下の帯の操作の案内が消えなかった（pointerleave を document で受けていて、起きなかった）
  - CRUD 表と列の使われ方の表で、1 文字の見出しが数の札の右肩に乗り、ずれて見えた（利用者の指摘）。見出しと札を列の中央にそろえた
  - 表の行にマウスを乗せたときの色の指定が CSS に二重にあった
  - README のファイルの一覧の Enter の説明が、SQL の無いファイル（「ソース」のタブに表示する）と合っていなかった。「検索の書き方」の画面の「画面の案内を表示する」の説明文を、読点の続かない文に直した

## 2026-12-06 前回のレビューで対象外にした所のセルフレビュー

- 観点: 技術的な正しさ、日本語の表記、横展開
- 範囲: 前回（同じ日の 1 回目）に対象外にした stop.bat と `Launcher.stop`、`build.bat` のアプリの終了、ソースのタブ（`app.js` の表示・語の選び方・定義の候補、`WebServer` の `/api/source` と `/api/definition`、`CallGraph.definitionsOf`）、列の検索の `SELECT *`（`SearchQuery` の列の比べ方と色付け）と、コミット b3cc719 の差分。ソースのタブは開発用に起動したアプリで確かめた。`ColumnUsages` と `SqlAnalyzer` の副問い合わせをたどる処理は、テストを読むだけにした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 3 件。3 件を直した（この記録と同じコミット）
  - 「ソース」のタブで、語の右の空いた所を押しても、その語を押したことになった（ブラウザが行の中で最も近い文字の位置を返すため）。押した位置が語の上にあるときだけ語とするようにした。右クリックのメニューも同じ
  - ファイルの一覧で、SQL の無いファイルをキーボードで開くと、フォーカスが「ソース」のタブに移り、一覧を続けてたどれなかった
  - `/api/source` のパスの説明とファイルの一覧を取る関数の説明が、ファイルの一覧にすべてのファイルを出す変更の前のままだった

## 2026-12-06 検索と呼び出し元の漏れと誤りのレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: SQL の検索（`SearchQuery`）、呼び出し元の検索（`CallerFinder`、`Declarations`）、呼び出しの木（`CallGraph`）、`${...}` の値（`VariableTracer`）、README の該当する節と `local-samples` の説明。書き方ごとに見つけるべき呼び出しと見つけてはいけない呼び出しを並べた試験用のソース（`src/test/resources/callers`、`graphpatterns`）と、Entity や Map を渡す会員のサンプル（`local-samples/src/main/java/sample/member`）を作り、開発用に起動したアプリでも確かめた。影響範囲の経路の組み立て（`Impact`）、SQL の解析（`SqlAnalyzer`、`ColumnUsages`）、Provider の SQL の組み立ては、既存のテストを読むだけにした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 19 件。19 件を直した（この記録と同じコミット）。`SearchQuery` には指摘なし
  - 呼び出し元の検索が見つけなかった書き方（8 件）: mapper の default メソッドから同じ mapper の文を呼ぶ、ほかのクラスのフィールド・getter・レコードの成分・static のメソッドが返す mapper、`List.get(0)` や `Optional.orElseThrow()` で取り出した mapper、関数型の変数に入れるラムダと `X.class` と一緒に渡すラムダの引数、MyBatis-Plus の `ServiceImpl<UserMapper, User>` の `baseMapper`、内側のクラスから外側のクラスの親クラスのフィールド、定数・ローカル変数・条件演算子で組み立てた文の id、namespace を省いた文の id
  - 呼び出しの木が経路をつながなかった書き方（4 件）: レコードの成分と static の定数、ほかのオブジェクトの getter とフィールド、入れ物から取り出した要素、親クラスの型引数で決まる型変数のフィールド
  - `${...}` の値（5 件）: Map や Entity に入れた値を読んでいなかった。初期値の無いフィールドを、コンストラクターで値を入れていても空の文字列としていた。ループの中で mapper を呼んだあとに入れた値（次の回に届く）を候補にしていなかった。getter や setter が値を変えるときも、入れた値をそのまま使っていた。`${address.city}` の説明が「2 段より深い値」となっていて、値と合わなかった
  - 説明（2 件）: README に「id を組み立てて渡す呼び出しは見つけられない」とあり、定数で組み立てた id を見つけるようになったあとの動作と合わなかった。`local-samples/README.md` の文の数と、`CustomerMapper.updateGrade` を入口まで届かない例としていた説明が古かった

## 2026-12-06 検索と呼び出し元の漏れと誤りのレビュー（2 回目）

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 読み込むフォルダの選び方（`MapperScanner` のフォルダのたどり方）、`<selectKey>` の SQL（`SqlResolver`、`JavaMapperReader`）、文の操作の判定（`SqlAnalyzer` の INSERT と MERGE）、呼び出し元の検索の継承・型変数・共通の DAO（`CallerFinder`）、呼び出しの木のメソッドの外のコードと型変数（`CallGraph`）、README と条件を組み立てるダイアログの該当する説明。試験用のソース（`src/test/resources/generics`、`hidden`、`wrappers`、`typevars`）を作り、呼び出し元の検索で見つけた呼び出しがすべて呼び出しの木のメソッドに結び付くかを、試験用のソースのすべてで確かめた。Provider の SQL の組み立て、`ColumnUsages` の列の判定、画面の動作は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 10 件。10 件を直した（この記録と同じコミット）
  - ビルドの出力と同じ名前のフォルダ（`target`、`build`、`bin`、`out`）を、`src` の下のパッケージのフォルダ（`com/example/batch/out`）でも読んでいなかった
  - 開けないフォルダを、警告せずに読み飛ばしていた
  - `<selectKey>` と `@SelectKey` の SQL を検索の対象にせず、そのテーブルと列を文のテーブルと列に含めていなかった
  - `ON DUPLICATE KEY UPDATE` と `ON CONFLICT ... DO UPDATE` を書いた INSERT を、更新する文に数えていなかった。MERGE を、WHEN に書いた操作によらず作る文と更新する文に数え、`DELETE WHERE` や `WHEN MATCHED THEN DELETE` の削除を数えていなかった
  - 呼び出し元の検索が mapper XML の無い継承元のインターフェース（`BaseMapper<T>`）の型の変数と default メソッド、型変数で宣言した mapper の変数（`M extends BaseMapper<T>`）からの呼び出しを見つけていなかった
  - 呼び出し元の検索が引数の文字列をそのまま文の id として SqlSession に渡す共通の DAO のメソッドを通した呼び出しを見つけていなかった
  - 呼び出し元の検索が id の前に namespace を付けて SqlSession に渡す共通の DAO（`session.selectList(namespace + "." + id, p)`）を通した呼び出しを見つけていなかった。namespace が決まらない呼び出しは、同じ id の文をすべて「namespace 不明」の印を付けた呼び出し元にした（漏れを防ぐため、誤りを含みうる候補として出す）
  - 呼び出しの木が、フィールドの初期値、初期化ブロック、レコードのコンパクトコンストラクター、enum の定数ごとに書いたメソッドの中の呼び出しを持っていなかった。そのため、呼び出し元の検索が見つけた呼び出しが、影響範囲の経路から抜けていた
  - 呼び出しの木が型変数で宣言した変数からの呼び出しを、型変数を宣言した親クラス自身のメソッドの中（`BaseCtl<S>` の `service.run()`）と、メソッドの型変数（`<T extends Svc>`）でたどっていなかった
  - README に、フィールドの初期値と型変数のフィールドからの呼び出しを「たどらない」と書いてあり、MERGE の数え方の説明も古かった。条件を組み立てるダイアログの操作のツールチップも同じだった

## 2026-12-06 検索と呼び出し元の漏れと誤りのレビュー（3 回目）

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: アノテーションの読み込み（`JavaMapperReader`）、resultMap のネストした select（`NestedSelects`）、クラスの中に書いたインターフェースを呼ぶコードの検索（`CallerFinder`、`CallGraph`）、`${...}` で受け取るテーブルの検索と CRUD 表（`SearchQuery`、`WebServer`）、コマンドラインの読み込み（`Cli`）、mapper XML の書き方の違い（BOM、DTD の無いもの、単一引用符、Shift_JIS、`.XML`、実体参照）、README の該当する説明。書き方ごとに試験用のソースを作って確かめた。Provider の SQL の組み立て、`ColumnUsages` の列の判定、画面の動作は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）。mapper XML の書き方の違いには指摘なし
  - クラスの中に書いた mapper インターフェース（namespace は `Outer$InnerMapper`）を呼ぶコードを、呼び出し元の検索と呼び出しの木が見つけていなかった
  - `FROM ${table}` の文が、呼び出し元が渡す値（`"sales"`）のテーブルの検索（`table:sales`、`select:sales`）と CRUD 表に出なかった。コマンドラインは `${...}` の値を読んでいなかった
  - import せずに完全な名前（`@org.apache.ibatis.annotations.Select`）で書いたアノテーションの文を読んでいなかった
  - 同じく完全な名前で書いた `@ResultMap`、`@Results`、`@One`、`@Many`、`@Arg` を読まず、ネストした select の呼び出し元を足していなかった

## 2026-12-06 Provider の SQL と列の判定のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: Provider の SQL の組み立て（`ExprEvaluator`、`SqlBuilderRenderer`）、構文解析のエラー（`SqlAnalyzer`）、SQL の全体を `${...}` で受け取る文（`MapperScanner`）、列の判定（`ColumnUsages`、`SqlAnalyzer` の列の集め方）、README の該当する説明。Provider の書き方 18 通りと、列の判定を調べる SQL 27 通りを作って確かめた。呼び出し元の検索、影響範囲、画面の動作は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 6 件。6 件を直した（この記録と同じコミット）。SQL ビルダーの句の並び（JOIN の種類の順、OR と AND、LIMIT と OFFSET、複数行の INSERT）、テキストブロック、`ProviderMethodResolver`、`ProviderContext` を受け取るメソッドには指摘なし
  - Provider がほかのクラスの static メソッド（`SqlHelper.selectAll("t")`）、親クラスのメソッド、static import したメソッドで組み立てる SQL を、`${...}` のまま残していた。テーブルも取り出せなかった
  - SQL ビルダーを、ほかのクラスや親クラスのメソッドに渡して足した WHERE を、知らせずに SQL から落としていた。SQL ビルダーを返すメソッド（`Conditions.base("t").WHERE(...)`）の SQL も組み立てていなかった
  - SQL の全体が `${...}` の文で、構文解析できない理由に Java の内部のエラー文（`Cannot invoke ... because ... is null`）を表示していた
  - `<select>${sql}</select>` のように SQL の全体を受け取る文は、呼び出し元が SQL の文字列を渡していても、テーブルと列が空で、テーブルの検索と CRUD 表に出なかった
  - ウィンドウ関数の `PARTITION BY` と `ORDER BY`、`WINDOW` 句、集計関数の中の ORDER BY（`STRING_AGG`、`WITHIN GROUP`、`KEEP`、`GROUP_CONCAT`）、`FILTER (WHERE ...)` に書いた列を、どの句の列にも数えていなかった。`GROUP_CONCAT` の中の列はまったく数えていなかった
  - `JOIN ... USING (user_id)` の列を「?.user_id」にして、`join:orders.user_id` の条件で見つけられなかった

## 2026-12-06 動的 SQL の展開と検索のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: mapper XML の動的 SQL の展開（`SqlResolver`）、検索語と絞り込みの条件の一致（`SearchQuery`、`app.js` の検索語の区切り方）、DB ごとの書き方の構文解析（`SqlAnalyzer`、`TableExtractor`）、README の該当する説明。動的 SQL 15 通り、検索の条件 44 通り、DB ごとの書き方 45 通り（Oracle、MySQL、PostgreSQL、SQL Server、DB2）を作って確かめた。呼び出し元の検索、影響範囲、Provider、画面の表示は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）。動的 SQL の展開（`<where>` の小文字の `and` と改行の前の `AND`、`<trim>` の `|` で区切った prefixOverrides、`<set>`、入れ子の `<foreach>`、include の `<property>`、CDATA）と、全角の空白で区切った検索語、Windows の区切り文字（`\`）で書いたファイルのパスには指摘なし
  - SQL Server の角かっこの名前（`[dbo].[Users]`）を書いた SQL を構文解析できず、列を 1 つも取り出していなかった。`col:` や `where:` の検索と列の使われ方の表に出なかった
  - SQL Server の `OUTPUT inserted.id` と MySQL の `LOCK IN SHARE MODE` を書いた SQL を構文解析できず、列を取り出していなかった
  - 構文解析できない Oracle の `INSERT ALL INTO a ... INTO b ...` で、2 つ目からの書き込み先を「読む」テーブルにしていた
  - 閉じていない `"` を含む検索語（入力の途中の `"order`）で、`"` も探す文字に含めて、1 件も一致しなかった

## 2026-12-06 Provider、列の判定、検索を直した変更のセルフレビュー

- 観点: 技術的な正しさ、横展開、日本語の表記
- 範囲: この日の 3 回のデバッグ（「検索と呼び出し元の漏れと誤りのレビュー（3 回目）」「Provider の SQL と列の判定のレビュー」「動的 SQL の展開と検索のレビュー」）で変えたコード（`NestedSelects`、`ExprEvaluator`、`SqlBuilderRenderer`、`JavaMapperReader`、`MapperScanner`、`SqlAnalyzer`、`ColumnUsages`、`TableExtractor`、`SearchQuery`、`app.js` の検索語の区切り方）とテスト、README と REVIEWS.md の該当する説明。式の評価を変えたことが呼び出し元の検索（文の id の評価）と `${...}` の値に及ぼす影響も確かめた。それより前の変更と画面の動作は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）
  - Provider の親クラスのメソッドから呼ぶメソッド（`table()`）を親クラスのものとして読み、Provider に指定したクラスで上書きしたメソッドを使っていなかった。Provider のメソッドそのものが親クラスにあるときは以前からこうなっていた。この日の変更で、Provider のクラスから親クラスの補助のメソッドを呼ぶ場合にも同じ誤りが出るようになっていた
  - `super.table()` を、子クラスで上書きしたメソッドとして読んでいた
  - `UPDATE t SET ... FROM a JOIN b USING (k)` の `k` を、FROM のテーブル `a` ではなく、更新するテーブル `t` の列にしていた
  - `${sql}` の文で、呼び出し元が渡す SQL からテーブルを取り出せなかったときも、詳細の「注意」に「テーブルと列を取り出した」と書いていた

## 2026-12-06 影響範囲の入口と `${...}` の値のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 影響範囲の呼び出しのたどり方と入口の見分け方（`CallGraph`、`app.js` の入口の種類）、`${...}` を置き換える値の読み込み（`ConfigProperties`、`SpringXmlBeans`、`MapperScanner` のファイルの集め方）、README の該当する説明。呼び出しと入口の書き方 16 通り、`${...}` の値の書き方 10 通りを作って確かめた。Spring で渡した値と mybatis-config.xml の値のどちらを優先するかは、MyBatis 3.5.14 と mybatis-spring 2.1.2 の jar を逆アセンブルして確かめた。検索、呼び出し元の検索、Provider、列の判定、画面の表示は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 8 件。8 件を直した（この記録と同じコミット）。メソッド参照（`this::one`、`core::touch`、`Optional` の `ifPresent`、コンストラクター参照のあと）、`Outer.this`、可変長引数、`getBean`、テンプレートメソッドには指摘なし
  - static import したメソッドの呼び出し（`util(core)`）をたどらず、経路がそこで切れていた
  - JAX-RS の `@GET` や `@POST` を付けたメソッドを入口にせず、「呼び出し元が見つからないメソッド」に出していた
  - `CommandLineRunner` と `ApplicationRunner` の `run`、`@PostConstruct`、`InitializingBean` の `afterPropertiesSet` を入口にしていなかった
  - Quartz のジョブの `execute` と、Spring Batch の `Tasklet`、`ItemReader`、`ItemProcessor`、`ItemWriter` のメソッドを入口にしていなかった
  - application.yml の `mybatis.configuration-properties` を読まず、`${...}` をそのまま残していた
  - Spring の XML の設定ファイルで `SqlSessionFactoryBean` の `configurationProperties` に書いた値を読んでいなかった
  - `mybatis.configurationProperties.x` や `mybatis.configuration_properties[a.b]` のように書いたキーを読んでいなかった。Spring はこれらを `mybatis.configuration-properties` と同じキーとして扱う
  - mybatis-config.xml と application.properties に同じ名前の値があるとき、mybatis-config.xml の値を使っていた。MyBatis は Spring から渡した値を優先する

## 2026-12-06 CRUD の判定と新しい Java の書き方のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 文の操作とテーブルの判定（`SqlAnalyzer`、`TableExtractor` の推定）、Java のソースの読み込み（`JavaSources`）、変数の型の決め方（`Declarations`）、SqlSession に渡す文の id の評価（`CallerFinder`、`ExprEvaluator`）、README の該当する説明。操作の判定を調べる SQL 33 通りと、Java の書き方 13 通り、文の id の組み立て方 12 通りを作って確かめた。列の判定、Provider、画面の表示は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 9 件。9 件を直した（この記録と同じコミット）。upsert（`ON CONFLICT DO UPDATE`、`ON DUPLICATE KEY UPDATE`）、MERGE、`DELETE ... USING`、複数の文をつないだ SQL、`LATERAL`、`UNNEST`、`VALUES` の表、パターンの switch、レコードのパターン、`yield`、テキストブロック、`CompletableFuture` に渡すラムダ、mapper の default メソッドには指摘なし
  - `SELECT ... INTO new_t FROM t` で作るテーブルを、テーブルの一覧と CRUD 表に出していなかった
  - `CREATE TABLE t2 AS SELECT ...` で作るテーブルを「読む」にしていた。`DROP TABLE` のテーブルも「読む」にしていた
  - `statementType="CALLABLE"` の文でよく書く `{call proc(?)}` を構文解析できず、エラーにしていた
  - データを書き換える `WITH moved AS (DELETE FROM src ...) INSERT INTO dst ...` で、Java の内部のエラー文（ClassCastException）を表示した。推定でも、`src` を「作る」テーブルにし、WITH の名前 `moved` もテーブルにしていた
  - 構文解析できない SQL の推定で、`ON DUPLICATE KEY UPDATE v = ...` の `v` や `FOR UPDATE NOWAIT` の `NOWAIT` をテーブルにしていた
  - Java 22 の名前の無い変数（`catch (Exception _)`）を書いたファイルを解析できず、ファイルの中の呼び出しをすべて落としていた
  - `var m = userMapper;` のように、ほかの変数やフィールドを入れた `var` の変数からの呼び出しを、呼び出し元の検索と影響範囲で見つけていなかった。`for (var m : mappers)` も同じだった
  - `session.selectOne(UserMapper.class.getName() + ".find")` のように `Class` の名前で組み立てた文の id を読んでいなかった
  - `String.format`、`String.join`、`StringBuilder` で組み立てて SqlSession に渡す文の id を読んでいなかった。共通の DAO が `String.format("%s.%s", NS, id)` で組み立てる id も同じだった

## 2026-12-06 CRUD の判定と文の id の評価のセルフレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 直前の「CRUD の判定と新しい Java の書き方のレビュー」で変えたところ（`TableExtractor` の推定、`SqlAnalyzer` の CREATE、DROP、SELECT INTO、`{call}` の扱い、`JavaSources` の `_` の置き換え、`Declarations` の `var` の型、`ExprEvaluator` と `CallerFinder` の文の id の評価）と README の該当する説明。SQL 19 通りを作って確かめ、`Class` の名前のメソッドの値は JDK 21 で動かして確かめた。直前のレビューより前の回で変えたところ（影響範囲の入口、`${...}` の値、画面）は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 5 件。5 件を直した（この記録と同じコミット）
  - 構文解析できない SQL の推定で、`SELECT id, is_delete FROM t` の `t` を「削除する」テーブルにしていた。直前の語が `DELETE` で終わるかだけを見ていたため。`pre_merge INTO x` の `x` も同じ理由で「作る」に加えて「更新する」にしていた
  - 構文解析できない `DROP TABLE a, b`（JSqlParser は複数のテーブルを読めない）と `TRUNCATE` で、テーブルを 1 つも出していなかった
  - `DROP INDEX idx` の索引の名前を、読むテーブルとして出していた。`DROP VIEW` のビューも「読む」にしていた
  - `Outer.Inner.class.getTypeName()` を `n.m.Outer.Inner` にしていた。Java は `getName()` と同じく `n.m.Outer$Inner` を返すので、文の呼び出しを見つけていなかった
  - 共通の DAO の namespace を読むところで、`mapper.getTypeName()` を読んでいなかった

## 2026-12-06 列の判定と呼び出しを書く場所のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 列の判定（`ColumnUsages`）、呼び出し元の検索と影響範囲での式の型の決め方（`Declarations`、`CallerFinder`、`CallGraph`）、フィールドの初期値の扱い（`CallGraph`、`CallerFinder`）、README の該当する説明。列の書き方 65 通り（`${...}` を含むもの 9 通りを含む）と、mapper を呼ぶ場所と書き方 37 通りを作って確かめた。CRUD の判定、Provider、画面の表示は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 6 件。6 件を直した（この記録と同じコミット）。JOIN、副問い合わせ、WITH、`LATERAL`、`CROSS APPLY`、`USING`、ウィンドウ関数、MERGE、複数テーブルの UPDATE、無名クラス、ローカルクラス、enum の定数の本体、レコードのコンパクトコンストラクター、`Optional`、メソッド参照、switch 式には指摘なし。`FOR UPDATE OF t.v` の列と、`INTERVAL ${days} DAY` のように値を受け取る `${...}` は直していない（前者は使う人が探す列ではなく、後者は `${...}` が列か値かを SQL から決められないため）
  - `SELECT u.name AS n ... ORDER BY n` のように ORDER BY に別名を書いた文で、`users.name` を ORDER BY の列に数えていなかった。別名が列の名前と同じ `SELECT name AS name ... ORDER BY name` も同じだった
  - `ORDER BY 2` や `GROUP BY 1` のように項目の番号を書いた文で、その項目の列を数えていなかった
  - `SELECT id FROM users UNION SELECT user_id FROM orders ORDER BY id` の `id` を、テーブルの決まらない「?.id」にしていた
  - `o instanceof UserMapper m` や `case UserMapper m ->` のパターンの変数からの呼び出しを、呼び出し元の検索と影響範囲で見つけていなかった
  - 配列の要素（`mappers[0].find()`、可変長引数を含む）と条件演算子（`(f ? a : b).find()`）からの呼び出しを見つけていなかった
  - ラムダやメソッド参照を入れたフィールド（`Runnable task = () -> mapper.touch();`）を `task.run()` や `executor.submit(task)` で動かす経路を、影響範囲でたどれず、コンストラクターから呼ぶ経路だけを出していた。呼び出し元の一覧ではフィールドの初期値の中の呼び出しをクラスの名前だけで表示していた

## 2026-12-06 同じ名前の mapper、XML の文字コード、`${...}` の値のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: 別のモジュールにある同じ単純名の mapper の結び付け（`CallerFinder`）、mapper XML の読み込み（`MapperScanner`、`XmlLoader`）、呼び出し元が `${...}` に渡す値の読み方（`VariableTracer`）、README の該当する説明。同じ単純名の mapper を呼ぶ書き方 9 通り、文字コードと古い形式の XML 2 通り、`${...}` に値を渡す書き方 21 通りを作って確かめた。影響範囲、列の判定、画面の表示は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 8 件。7 件を直した（この記録と同じコミット）。1 件は直さない（理由: enum のメソッドの中の処理（`name().toLowerCase()`）まで値を求めるには、メソッドの中身を実行するのと同じ扱いが要るため）。同じ単純名の mapper（import、`*` の import、完全な名前、同じパッケージ、`getMapper`、文の id の文字列）には指摘なし
  - `encoding="Shift_JIS"` と宣言した mapper XML の `①` のような機種依存文字を、Java の Shift_JIS で読んで文字化けさせていた。その文字で検索しても見つからなかった
  - iBATIS 2 の SQL マップ（`<sqlMap>`）を、警告を出さずに読み飛ばしていた
  - enum の型の変数を使う `kind.name()` の値を「値が決まらない」にしていた
  - switch 式（`switch (k) { case 1 -> "x1"; default -> "x2"; }`）で決める値を読んでいなかった
  - `if` と `else` で値を入れるローカル変数を「値が決まらない」にしていた
  - 同じクラスの `private` のメソッドが返す定数を読んでいなかった
  - `String.format("log_%d", 2024)` の値を読んでいなかった
  - `Kind.ARCHIVE.table()` のように enum のメソッドが返す値（直していない）

## 2026-12-06 MyBatis Generator の文、推定するテーブル、継承した mapper のレビュー

- 観点: 技術的な正しさ（漏れと誤った結果）、横展開、日本語の表記
- 範囲: MyBatis Generator が作る mapper XML（`*ByExample` などの 7 文）と MyBatis Dynamic SQL の mapper（`SqlProviderAdapter` と default メソッド）の読み込みと呼び出し元（`SqlAnalyzer`、`JavaMapperReader`、`CallerFinder`）、構文解析できない SQL のテーブルの推定（`TableExtractor`）、継承元のインターフェースに書いたアノテーションの文、`${...}` の値の詳細と呼び出しの流れの文言（`VariableTracer`、`app.js`）、README の該当する説明。画面は前回の変更の確認（影響範囲のフィールドのラムダ、`${...}` の値の表示）だけで、今回の変更のあとは開いていない。CRUD 表と列の使われ方の表の集計は対象外にした
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 6 件。5 件を直した（この記録と同じコミット）。1 件は直さない（理由: 呼び出し元と影響範囲は、継承した mapper からの呼び出しも継承元の文の呼び出しとして見つけている。文を mapper ごとに分けるには、呼び出し元の結び付け方を変える必要がある。README の制限に書いた）
  - MyBatis Generator の `selectByExample` で、`${criterion.condition} #{criterion.value}` と `order by ${orderByClause}` を含む分岐を構文解析できず、「4 通りの SQL のうち 2 通りは解析できませんでした」と表示していた
  - 構文解析できない SQL のテーブルの推定で、`--` と `/* */` のコメントや、`'FROM x'` のような文字列の中の名前をテーブルにしていた
  - MyBatis Dynamic SQL の mapper の default メソッドが `this::selectMany` で呼ぶ文に、呼び出し元と影響範囲の経路が無かった
  - `SqlProviderAdapter` を使う文に「Provider のクラス SqlProviderAdapter のソースがフォルダの中に見つかりません」と表示していた。SQL は呼び出し元が Java で組み立てるので、その理由を表示するようにした
  - `${...}` の値の詳細の「〜の値はたどりません。」と、呼び出しの流れの「ここから先はたどりません。」を、その箇所でたどっていないことが伝わるように「たどっていません。」に改めた（利用者の指摘）
  - 継承元のインターフェースに書いたアノテーションの文を、MyBatis は継承した mapper ごとに登録するが、ここでは継承元の文として 1 つだけ表示している（直していない）

## 2026-12-06 README を読まない利用者が調べ漏れに気づけるかのレビュー

- 観点: README の制限に書いた読めないもの（ライブラリが作る文、Kotlin のソース、MyBatis Generator の Example、リフレクションなど）が、画面に出ずに検索、呼び出し元、影響範囲、CRUD 表、列の使われ方の表の結果から抜けるか。日本語の表記、横展開
- 範囲: README の「制限」と、読み込み（`MapperScanner`）、呼び出し元の検索（`CallerFinder`）、画面の集計と詳細（`app.js`、`index.html`）。MyBatis-Plus の mapper と Example のクラスと Kotlin のファイルを置いたフォルダを画面で読み込み、警告の一覧、CRUD 表、列の使われ方の表、影響範囲、呼び出し元の無い文の詳細を確かめた。影響範囲の「文から呼び出し元へ」と「呼び出しの流れ」のタブの、呼び出し元が無いときの文言は画面では確かめていない。jar の中にしかない mapper は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 3 件。3 件を直した（この記録と同じコミット）
  - MyBatis-Plus の `selectById` のように SQL の見つからない文の呼び出しは、どの画面にも出ず、そのテーブルが検索と CRUD 表から抜けていた。読み込みのときに見つけて警告に出し、CRUD 表、列の使われ方の表、影響範囲の件数の行に注記と「警告を見る」のボタンを出すようにした
  - Kotlin のソース、ライブラリの型を継承した mapper、MyBatis Generator の Example のクラスがあっても、読んでいないことを画面で知らせていなかった。読み込みの警告に出すようにした
  - 呼び出し元が見つからない文で、使われていないとは限らないことを、ツールチップでしか知らせていなかった。詳細の本文に出すようにした

## 2026-12-06 SQL の見つからない mapper の呼び出しの検出のデバッグ

- 観点: 技術的な正しさ（誤検出と漏れ）、速さ、日本語の表記、横展開
- 範囲: 前回の変更（c0b9de1）の、SQL の見つからない mapper の呼び出しの検出（`CallerFinder`）と、ライブラリの型の検出（`LibraryMappers`）、集計の注記（`app.js`）。`@Flush`、同じ単純名の MapStruct の mapper、static メソッド、Object のメソッド、`SqlSessionDaoSupport`、MyBatis-Plus の `ServiceImpl` と `IService`、MyBatis Dynamic SQL の `CommonCountMapper` を書いたフォルダを作って確かめた。Java のファイル 3,000 個のフォルダで、読み込みの時間が変わらないことを確かめた。画面は警告の一覧、影響範囲の注記、「文から呼び出し元へ」と「呼び出しの流れ」のタブの呼び出し元が無いときの文言を確かめた。MyBatis-Flex、通用 Mapper、io.mybatis の実際のライブラリの型の名前は確かめていない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 7 件。6 件を直した（この記録と同じコミット）。1 件は直さない（理由: `JdbcTemplate` の `update` などに `com.example.UserMapper.x` のような文の id の形の文字列を渡すと、SQL の見つからない文の id として警告に出る。SQL の文字列はこの形にならないので、実際のコードではまず起きない）
  - MyBatis の `@Flush` を付けたメソッドの呼び出しを、SQL の見つからない mapper の呼び出しとして警告していた
  - mapper と同じ単純名のほかのクラス（MapStruct の `UserMapper`）を、import せずに同じパッケージから使う呼び出しを、mapper の呼び出しとして扱っていた。SQL の見つからない呼び出しとして警告し、文と同じ名前のメソッドなら呼び出し元にも数えていた
  - MyBatis-Plus の `IService` を継承したインターフェースを、ライブラリの mapper として扱い、そのメソッドの呼び出しを SQL の見つからない mapper の呼び出しにしていた。サービスの型として別の警告に分けた
  - MyBatis-Plus の `ServiceImpl` を継承したクラスの `baseMapper.selectById(id)` と `getBaseMapper().selectList(null)` を、SQL の見つからない呼び出しとして見つけられなかった
  - MyBatis Dynamic SQL の mapper の default メソッドが `this::count` で呼ぶ `CommonCountMapper` の文を、default メソッドと同じ名前なので除いていた
  - CRUD 表などの注記は SQL の見つからない呼び出しが無いと出ないので、`IService` のメソッドしか使わないプロジェクトでは何も出なかった。ライブラリの型を継承した mapper かサービスのクラスがあれば、注記を出すようにした

## 2026-12-06 調べ漏れの知らせが届かない画面と出力のデバッグ

- 観点: 調べ漏れの知らせ（警告と注記）が、結果を見る画面と、結果を貼った先で読む人に届くか。日本語の表記、横展開
- 範囲: SQL の一覧、`called:no` の絞り込み、影響範囲の「Markdown をコピー」、CRUD 表・列の使われ方の表・影響範囲の注記（`app.js`、`index.html`、`app.css`）と、読めなかったファイルの数（`LoadResult`、`WebServer`）。画面は SQL の一覧の注記と `called:no` の注意、影響範囲の Markdown を確かめた。CSV の出力とコマンドライン（`cli.bat`）は対象外にした（コマンドラインは警告を標準エラーに出す）
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 4 件。4 件を直した（この記録と同じコミット）
  - いちばん使う SQL の一覧に、一覧に入っていない文（ライブラリが作る文、Kotlin のソースの文など）があることの注記が無かった。一覧の上に 1 行で出し、押すと理由を読めるようにした
  - `called:no` で絞り込んだ一覧に、使われていないとは限らないことの注意が無かった
  - 影響範囲の「Markdown をコピー」で貼った先では、呼び出し元が見つからない文の注意と、経路に入っていない呼び出しがあることが分からなかった
  - 解析できない mapper XML や Java のソースがあっても、CRUD 表などの注記に出なかった。その文や呼び出しは結果から抜けるので、読めなかったファイルの数を注記に出すようにした

## 2026-12-06 ライブラリが作る文の注記の出し方の見直し

- 観点: 利用者の指摘（「MyBatis Dynamic SQL、MyBatis-Plus が作る文（SQL がソースに無い文）の経路は、ここに入っていません。」の注記が毎回入るか）。技術的な正しさ（MyBatis-Plus のテーブル名の決め方）、日本語の表記
- 範囲: 注記を出す条件（`app.js` の `gapText`、`WebServer` の `gaps`、`SearchQuery.mayUseTable`）と、エンティティからのテーブルの推定（`LibraryMappers`、`ConfigProperties`）。MyBatis-Plus のテーブル名の規則は、MyBatis-Plus のソース（`TableInfoHelper`、`StringUtils.camelToUnderline`、`TableName`）で確かめた。Spring Boot の設定のキー（`mybatis-plus.global-config.db-config.table-prefix`）は、ソースでは確かめていない。MyBatis-Flex、通用 Mapper、io.mybatis のテーブル名の規則は確かめていないので、推定しない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 1 件。1 件を直した（この記録と同じコミット）
  - ライブラリの型を継承した mapper かサービスのクラスがあると、検索と関係なく、すべての画面と Markdown に同じ注記が出ていた。毎回出る注記は読まれなくなり、本当に漏れがあるときに見落とされる。MyBatis-Plus の文はエンティティからテーブルを推定し、テーブルを指定した検索では、そのテーブルと一致するときだけ注記に数えるようにした。SQL の見つからない mapper の呼び出しの数も、同じ規則で数える

## 2026-12-06 MyBatis-Plus の文のテーブルの推定のデバッグ

- 観点: 技術的な正しさ（テーブルを指定した検索で、関係のある注記が消える漏れ）、日本語の表記、横展開
- 範囲: 前回の変更の、MyBatis-Plus の文のテーブルの推定（`LibraryMappers`、`ConfigProperties`）と注記の数え方（`WebServer` の `gaps`、`SearchQuery`）、警告の文言（`MapperScanner`）。宣言したメソッド、Wrapper の副問い合わせ、mybatis-plus-join、設定ファイルが複数あるとき、schema を書いたフォルダを作って確かめた。schema の付け方、`BaseMapper` のメソッド、Wrapper のメソッドは MyBatis-Plus のソース（3.0 のブランチの `TableInfoHelper`、`GlobalConfig`、`BaseMapper`、`Func`、`Join`、`Update`）で、mybatis-plus-join の型のパッケージは、そのソース（`MPJBaseMapper`、`JoinMapper`）で確かめた。画面での表示は確かめていない（注記の文言と出し方は前回から変えていない）
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 5 件。5 件を直した（この記録と同じコミット）
  - mapper に書いた、XML も注釈も無いメソッドの呼び出しにも、エンティティのテーブルを当てていた。ライブラリが作る文ではないので、ほかのテーブルを使うことがある。`BaseMapper` のメソッドの呼び出しだけにテーブルを当てるようにし、警告でもライブラリが作る文と分けて書くようにした
  - Wrapper の `inSql` や `apply` に書いた SQL のテーブル（副問い合わせの `orders` など）を見ていなかった。`table:orders` の検索で、その文の注記が出なかった
  - mybatis-plus-join の `MPJBaseMapper` を継承した mapper を、ライブラリの型として見つけていなかった。`selectJoinList` などの呼び出しを、警告にも注記にも出さなかった
  - `application.yml` と `application-prod.yml` で `table-prefix` が違うとき、先に読んだファイルの値で推定していた。どちらを使うかは起動のしかたで決まるので、推定しないようにした。Java のコードと Spring の XML で設定したときも同じにした
  - `@TableName` と `db-config` の schema を、テーブル名の前に付けていなかった

## 2026-12-06 c0b9de1 からの変更のセルフレビューとデバッグ

- 観点: 日本語の表記、技術的な正しさ（調べ漏れの注記が消える漏れ）、横展開
- 範囲: c0b9de1 からのコミットしていない変更のすべて（`CallerFinder`、`LibraryMappers`、`ConfigProperties`、`MapperScanner`、`SearchQuery`、`WebServer`、`app.js`、README、テスト）。画面では SQL の一覧の注記（`table:orders`、`table:customers`、`-called:yes`）と警告の一覧の文言を確かめた。CRUD 表と影響範囲は、サーバーが返す注記の値だけを確かめ、画面は見ていない。ドキュメントのコメントの置き場所の誤りは、変更していないファイル（`CallGraph`、`WebServer`）も直した
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 6 件。6 件を直した（この記録と同じコミット）
  - 1 つの `application.yml` の中で、`---` で区切ったプロファイルごとに `table-prefix` が違うと、最初の値で推定していた
  - `db-config: { table-prefix: t_ }` のように 1 行に書いた設定を読まずに、既定の規則でテーブル名を推定していた
  - `bootstrap.yml` を読んでいなかったので、Nacos などの設定サーバーから設定を読むプロジェクトでも推定していた。手元のファイルでは値が分からないので、推定しないようにした
  - SQL の一覧の `called:no` の注意を、そのときの検索窓の文字から決めていたので、検索窓を書き換えてから一覧の表示を切り替えると、検索した条件と合わなくなった。`-called:yes` の検索でも注意を出すようにした
  - `app.js` の `gapText` と `CallerFinder` の `inheritedMapperName` で、前の関数のドキュメントのコメントが新しく足した関数の上に残っていた
  - 変更していない `CallGraph`、`WebServer`、`app.js` にも、ドキュメントのコメントが 2 つ重なった所や、別の宣言の上に離れて残った所があった

## 2026-12-06 コードベース全体のリファクタリングの見直し

- 観点: 技術的な正しさ（呼び出し元の漏れと誤り）、横展開（同じ知識を複数の場所に書いていないか）、日本語の表記
- 範囲: `src/main/java` と `src/main/resources/web` の全体。行数の多いクラス（`WebServer`、`CallGraph`、`CallerFinder`、`VariableTracer`、`ExprEvaluator`）と `app.js` は、メソッドの一覧と、import を読む所と検索の書き方を扱う所を読んだ。`CallGraph`、`CallerFinder`、`VariableTracer` の型の推定のほかの部分、SQL の解析（`sql/`）、テストのコードは対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 3 件。3 件を直した（この記録と同じコミット）。勧めないとしたものが 2 件（`app.js` を複数のファイルに分けること、`CallerFinder` と `CallGraph` を 1 つにまとめること）
  - 型の単純名を import から決める処理が 5 つのクラスの 12 か所にあり、優先の順番がそろっていなかった。`CallerFinder` では `*` の import を同じパッケージより先に見ていて、名指しの import と `*` の import を同じ重みで扱う所もあった。同じ単純名の mapper が 2 つあると、もう一方の mapper の呼び出し元に出すことや、親クラスのフィールドからの呼び出しが漏れることがあった。static import も名指しのものより先に `*` のものを見ていた。`Imports` にまとめ、Java と同じ順番にした
  - 絞り込みの条件の名前（`table:`、`cond:` など）を、`SearchQuery` と `app.js` の両方に書いていた。`SearchQuery` の一覧をページに埋め込み、`app.js` はそれを使うようにした。検索語の区切り方（`"..."` の扱い）は、画面で入力のたびに使うので、両方に残した
  - `WebServer` が 2,100 行あり、HTTP の受け付けと、呼び出しの木の作り置き、影響範囲と呼び出しの流れの JSON、CSV の書き方が 1 つのクラスに入っていた。`CallGraphCache`、`GraphJson`、`ImpactJson`、`Csv` に分けた

## 2026-12-06 リファクタリングのセルフレビューとデバッグ

- 観点: 技術的な正しさ（呼び出し元の漏れと誤り、速さ）、横展開、日本語の表記
- 範囲: 5b91b4b からのコミットしていない変更のすべて（`Imports` と、それを使う `CallGraph`、`CallerFinder`、`ExprEvaluator`、`VariableTracer`、`LibraryMappers`、`SearchQuery`、`WebServer` から分けた 4 つのクラス、`app.js`、`index.html`、README、テスト）。同じ単純名の型が 2 つあるときの境界の場合（入れ子の型の import、パッケージの無いファイル、同じパッケージの mapper ではないクラス、呼び出しの木、定数のクラス）を試験用のソースで動かした。大きなプロジェクトで、読み込みと呼び出しの木を作る時間を変更前と比べた（どちらも変わらない）。画面では「条件を組み立てる」が検索欄の条件を読み取る所だけを確かめた
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 1 件。1 件を直した（この記録と同じコミット）。境界の場合のテストを 5 件足した
  - `app.js` で、絞り込みの条件の名前かどうかを `Object.hasOwn` で調べていた。`app.js` のほかの所は新しいブラウザでしか動かない書き方を使っていないので、古いブラウザ（Chrome 92 以前など）でも動く `Object.prototype.hasOwnProperty.call` にした

## 2026-12-07 呼び出しの書き方の網羅のデバッグ

- 観点: 技術的な正しさ（呼び出し元と呼び出しの木の漏れ）、横展開、日本語の表記
- 範囲: `CallerFinder`、`CallGraph`、`Declarations`。mapper の呼び出しの書き方 30 種類（`var`、メソッド参照、条件演算子、`Outer.this`、try-with-resources、ラムダ、無名クラス、ローカルクラス、enum、switch 式、パターン変数、レコード、`Optional`、`CompletableFuture`、`super.`、引数のクラスを返すヘルパーなど）を試験用のソースに書き、呼び出し元の検索と呼び出しの木の両方で見つかるかを確かめた。手元の試験用のプロジェクトで呼び出し元が見つからない文を一覧にし、ソースの中に同じ id を呼ぶ所が無いかも調べた（漏れは無かった）。`${...}` の値をたどる `VariableTracer` は対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 2 件。2 件を直した（この記録と同じコミット）
  - `super.userMapper.find()` と `super.getUserMapper().find()` を、呼び出し元の検索が見つけていなかった（呼び出しの木は見つけていた）。`this.` と同じに読むようにした
  - `SpringUtils.getBean(UserMapper.class)` のように名前が `getBean` か `getMapper` のものは読んでいたが、プロジェクトで書いた `<T> T bean(Class<T> type)` のようなヘルパーの戻り値の型が決まらず、呼び出し元にも呼び出しの木にも出ず、警告も出ていなかった。ソースからこの形のメソッドを集め、引数のクラスを戻り値の型にするようにした

## 2026-12-07 SQL の読み取りと `${...}` の値のデバッグ

- 観点: 技術的な正しさ（テーブルと列の読み取り、`${...}` の値の漏れ）、横展開、日本語の表記
- 範囲: `SqlAnalyzer`（WITH、UPDATE と DELETE の JOIN、upsert、MERGE、LATERAL、APPLY、CONNECT BY、ストアドプロシージャの呼び出し、FROM に書いた関数など）、`VariableTracer` と `ExprEvaluator`（`${...}` に渡す値の書き方 33 種類。ヘルパーと `super.` からの呼び出し、複数行の呼び出し、ラムダ、switch 式、テキストブロック、static import、enum のフィールドなど）、`Gaps` と `app.js` の「ここに入っていません」の注記。手元の試験用のプロジェクトで、変更の前と後の結果（テーブル、呼び出し元、`${...}` の値）と、読み込みと呼び出しの木を作る時間を比べた（試験用に足したソースのほかは変わらず、時間も変わらない）。画面ではプロシージャを呼ぶ文の注記を SQL の一覧、CRUD 表、影響範囲で確かめた。`CallerFinder` と `CallGraph` は前回の記録で見たので対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 3 件。3 件を直した（この記録と同じコミット）。Oracle の `INSERT ALL` は構文解析できず、列が分からない（テーブルは推定し、構文解析できなかった文として表示しているので、直さない）
  - `CALL p(?)`、`EXEC p ?` と、FROM や JOIN に書いた関数（`TABLE(f(?))`、`FROM f(?)`）の中で使うテーブルが分からないのに、注意も注記も出ていなかった。テーブルが 1 つも無い文になり、CRUD 表とテーブルの条件の検索に入らないことに気づけなかった。呼んでいる名前を文の注意に出し、テーブルの条件で検索したときの「ここに入っていません」の注記に数えるようにした
  - `${...}` に enum の定数のフィールドを渡す書き方（`Sort.NAME.column`、`Sort.NAME.getColumn()`、Lombok の `@Getter`、enum の型の変数の `sort.getColumn()`）の値が決まらなかった。定数の引数とフィールドの初期値から読むようにした
  - Provider の SQL で、enum の定数の `name()` とフィールドが `${式}` のまま残っていた。`${...}` の値と同じ規則で読むようにし、規則を `EnumFields` にまとめた

## 2026-12-07 公開されている MyBatis のプロジェクトとの突き合わせによるデバッグ

- 観点: 技術的な正しさ（呼び出し元と呼び出しの木の漏れ、知らせずに抜ける呼び出し）、横展開、日本語の表記
- 範囲: 前半は、手で書いた試験用のソースで、上の経路の書き方 28 種類、SqlSession に id を渡す書き方 18 種類、読み込むファイルの選び方を試した。後半は、公開されている 6 本のプロジェクト（RuoYi、RuoYi-Vue、mall、JeecgBoot、jpetstore-6、ruoyi-vue-pro。Java と XML と設定ファイルだけを取得）を読み込み、2 つの方法で漏れの候補を一覧にした。1 つは、文の id と同じ名前のメソッドを呼んでいる所を文字列で探し、呼び出し元の検索、呼び出しの木、SQL の見つからない呼び出しのどれにも入っていない所を出す方法。もう 1 つは、受け手の名前がプロジェクトのクラス名に対応する呼び出し（`userService.find()` と `UserService`）で、呼び出しの木に入っていない所を出す方法。どちらも、名前の重なるサービスのメソッドやテストのモックが候補に混じるので、候補は目で見て分けた。`${...}` の値をたどる処理は、条件演算子の id のほかは対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 7 件。6 件を直した（この記録と同じコミット）。1 件は直さない（理由: 下に書く）
  - `holder.new Inner()` で作った内部クラスのメソッドの呼び出しが、呼び出しの木に入っていなかった。`Holder.Inner i = holder.new Inner();` のように型を書いても、作った式の `Inner` を型にしていたので、ほかのクラスのファイルで型が決まらなかった
  - SqlSession に渡す id の一部を条件演算子で選ぶ書き方（`NS + (admin ? "findAll" : "findMine")`）が、どちらの文の呼び出し元にも入っていなかった。README には、条件演算子で選ぶ id は両方の id を呼び出すと書いていた
  - SqlSession に渡した id の値が決まらない呼び出し（メソッドの戻り値から組み立てた id、条件演算子の片方）は、警告も出さずに結果から抜けていた。警告に出すようにした
  - RuoYi の `SpringUtils.getAopProxy(this).selectDeptList(dept)` のように、渡した値と同じ型を返すメソッド（`<T> T getAopProxy(T invoker)`）の戻り値の型が決まらず、呼び出しの木に入っていなかった。RuoYi では、データ権限を確かめるメソッド（`checkDeptDataScope` など）から一覧のメソッドへの呼び出しが、影響範囲の経路から抜けていた
  - JeecgBoot に入っている xxl-job の `XxlJobAdminBootstrap.getInstance().getXxlJobLogMapper().load(id)` のように、ほかのクラスのメソッドの戻り値をつないだ式からの mapper の呼び出しが、呼び出し元の検索から抜けていた（25 か所。呼び出しの木は見つけていた）。この文は `called:no` の絞り込みで、使われていない文として出ていた
  - 型が決まらない式から、文の id と同じ名前のメソッドを呼んでいる所を、警告に出すようにした。初めは、名前が同じだけの呼び出しをすべて数えたので、ruoyi-vue-pro で 186 か所になり、本当の漏れは 1 つも含まれていなかった。式に mapper か dao の語があるものに絞り、Mockito の `verify(...)` と `when(...)` を除いた。6 本では、警告は ruoyi-vue-pro の 1 か所だけになった（id の値が決まらない SqlSession の呼び出しの警告と同じ行なので、そちらにだけ出す）
  - jpetstore-6 の `order.getLineItems().forEach(lineItem -> ...)` のように、メソッドの戻り値のリストの要素を受け取るラムダの引数は、型が決まらない。6 本では、呼んでいるのがエンティティの getter と setter だけで、SQL の経路に関係しないので、直さない

## 2026-12-07 JavaParser の Symbol Solver との突き合わせ

- 観点: 技術的な正しさ（呼び出し元と呼び出しの木の、mapper の呼び出しの漏れと誤り）
- 範囲: 前の節と同じ公開されている 6 本のプロジェクトで、文の id と同じ名前のメソッドを、受け手を書いて呼んでいる所すべて。呼び出し元の検索か呼び出しの木に入っているかと、JavaParser の Symbol Solver（javaparser-symbol-solver-core 3.27.0）で解いた受け手の型が mapper かを比べた。Symbol Solver には依存ライブラリの jar を渡さず、JDK とプロジェクトのソースだけで型を解かせた。SqlSession に文字列の id を渡す呼び出しは、Symbol Solver では比べられないので対象外
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 1 件。直した（この記録と同じコミット）。Symbol Solver だけが mapper の呼び出しと解いた所（いまの作りの漏れの候補）は、6 本とも 0 か所だった
  - 親クラスの型引数に mapper を書いたクラス（`ServiceImpl<SysDictMapper, SysDict>`）で、クラスの名前から static メソッドを呼ぶ所（JeecgBoot の `ResourceUtil.queryManyDictByKeys(...)`）を、型引数の mapper の呼び出しにしていた。宣言の見えない名前を親クラスのフィールドかもしれないとして扱い、型引数の mapper に同じ id の文があれば、その文を呼ぶものとしていたため。import などからクラスの名前と分かる名前は、親クラスのフィールドに見つからなければ、型引数の mapper の呼び出しにしないようにした

## 2026-12-07 Symbol Solver を使った呼び出しの木の突き合わせ

- 観点: 技術的な正しさ（呼び出しの木の漏れ）、横展開（呼び出し元の検索、Provider の SQL、${...} の値の読み方）、日本語の表記
- 範囲: 公開されている 5 本のプロジェクト（RuoYi、RuoYi-Vue、mall、JeecgBoot、jpetstore-6）の、テストを除く Java のソースのメソッドの呼び出し。JavaParser の Symbol Solver が呼び出し先をプロジェクトのメソッドと解いた呼び出しごとに、呼び出しの木にその行の辺があるかを確かめた。Symbol Solver が解けない呼び出し（依存ライブラリの型を通るもの、Lombok の getter など）は対象外。ruoyi-vue-pro は Symbol Solver の実行に時間がかかるので対象外（直す前と後で、消えた辺が無いことだけを確かめた）
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 6 件。5 件を直した（この記録と同じコミット）。1 件は直さない（理由: 下に書く）。直したあと、呼び出しの木に無い辺は、jpetstore-6 で 6 か所、RuoYi で 6 か所、RuoYi-Vue で 5 か所、mall で 0 か所、JeecgBoot で 2 か所になり、どれも直さない 1 件にあたる。直す前は JeecgBoot だけで 915 か所あった。6 本と試験用のフォルダで、直す前にあった辺はどれも残った
  - 同じ名前と同じ数の引数のオーバーロードは、片方の呼び出し元しか呼び出しの木に入れていなかった（jpetstore-6 の `Order.addLineItem(CartItem)` と `addLineItem(LineItem)`）。README には、引数の数が同じオーバーロードは区別しないと書いていた
  - catch の引数からの呼び出しが呼び出しの木に入っていなかった（RuoYi の `catch (CaptchaException e) { e.getMessage(); }`）。catch の引数の型を、いつも分からないものとしていたため
  - 小文字で始まるクラスの名前（JeecgBoot の `oConvertUtils`）から呼ぶ static メソッドが、呼び出しの木に入っていなかった。JeecgBoot の 915 か所のほとんどがこれにあたる。宣言の無い小文字の名前を、親クラスのフィールドとして扱っていたため。呼び出し元の検索、Provider の SQL、`${...}` の値でも、大文字で始まる名前しかクラスの名前として読んでいなかったので、合わせて直した
  - enum の定数の引数に書いた呼び出し（JeecgBoot に入っている xxl-job の `DO_NOTHING(I18nUtil.getString("..."))`）と、enum の中で enum の名前を付けずに書いた定数からの呼び出し（`MINISTER.getName()`）が、呼び出しの木に入っていなかった
  - 親クラスで宣言した入れ子のクラスを子クラスで名前だけで書いたもの（JeecgBoot の `QueryTable`）からの呼び出しが、呼び出しの木に入っていなかった。`${...}` の値でも、そのクラスの定数（`Cols.NAME`）の値を読めていなかったので、合わせて直した
  - メソッドが返すリストや配列の要素を受け取るラムダの引数（RuoYi の `user.getRoles().forEach(role -> ...)`）と、`Map.Entry` の `getValue()` の型は決まらない。5 本では、呼んでいるのがエンティティの getter だけで、SQL の経路に関係しないので、直さない

## 2026-12-07 画面の使い勝手のレビュー

- 観点: 操作の流れと画面の作り、日本語の表記
- 範囲: 画面の全体（最初の画面、読み込み、検索、SQL の一覧と詳細の欄、CRUD 表、影響範囲）。RuoYi-Vue を読み込み、1440×900 の画面で操作した。列の使われ方の表、呼び出しの流れ、ソースのタブ、条件を組み立てる画面、設定と警告の画面は、操作していない
- モデル: claude-opus-5-5（エフォート: 不明）
- 結果: 指摘 9 件。5 件は 7e521a1 で、3 件はこの結果を書き直したコミットで直した。1 件は直していない（理由: 利用者が直す指摘を選び、この 1 件は選ばなかったため）
  - 最初の画面の「はじめに」が、影響範囲と呼び出しの流れに触れていなかった。手順に 1 行足した
  - 読み込み中も、画面の下の欄が「フォルダを指定して読み込んでください。」のままだった。読み込み中は「読み込んでいます…」を、読み込めなかったときは「読み込めませんでした。」を出すようにした
  - フォルダの欄と「最近読み込んだフォルダ」のボタンがパスを先頭から表示するので、長いパスでは末尾のフォルダの名前が隠れ、3 件とも同じ書き出しで見分けられなかった。フォルダの欄は末尾が見えるように表示し、ボタンにはフォルダの名前を先に出すようにした
  - 影響範囲と CRUD 表を出す一覧の欄が、1440 幅でも 530px ほどで、影響範囲の経路が 2 行に折り返していた。一覧のタブの右端に「広げる」を付けた
  - 右の欄が狭いと、SQL の上のタブとチェックボックスの並びが右端で切れていた（「広げる」を確かめていて見つけた）。チェックボックスを次の行に送るようにした
  - 直していない: ファイルの一覧が、最初は SQL の無い Java のファイルまですべて並べる
  - 詳細の欄に、解析できた文でも「構文解析: OK」の行が出ていた。解析できなかった文の理由の行が目に付くように、解析できた文では出さないようにした（あとのコミット）
  - テーブル名で検索すると、`sys_user` で `sys_user_role` の文も当たり、`table:` の条件を知らないとテーブルで絞れなかった。検索語がテーブルの名前と同じで、名前にその語を含むほかのテーブルもあるときは、検索欄の下に `table:` の条件に置き換えるボタンを出すようにした（あとのコミット）
  - 一覧の欄と SQL のタブの上の案内が長かった。押したときの動きを見れば分かる説明を外して短くした（あとのコミット）
