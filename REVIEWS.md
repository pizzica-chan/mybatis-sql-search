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
