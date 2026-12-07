# MyBatis SQL Search

フォルダの下にある MyBatis の mapper XML と、mapper インターフェースの Java のソースを読み込み、各文（select / insert / update / delete）を SQL に展開して、SQL の内容で検索する Windows 向けのアプリです。展開した SQL を構文解析して、文が使うテーブルと、テーブルに対する操作（作る・読む・更新する・削除する）も表示します。画面はブラウザに表示します。

## できること

- フォルダの下の mapper XML（ルート要素が `<mapper>` のファイル）と、MyBatis のアノテーションで SQL を書いた Java のソースを読み込む
- 動的 SQL のすべての分岐を残して SQL に展開し、`/*IF name != null*/ ... /*END IF*/` のように条件をコメントで残した形と、コメントを除いた形で表示する
- 展開した SQL を構文解析し、文が使うテーブルと操作（C / R / U / D）、参照する列と、列を書いた句（WHERE や JOIN など）を取り出す
- テーブルごとに、そのテーブルを作る・読む・更新する・削除する文の数を表にする（CRUD 表）
- 列ごとに、その列を WHERE・JOIN・SELECT などのどこで使う文が何件あるかを表にする
- `update:users` や `cond:users.email` のような条件で、構文解析の結果から文を絞り込む。条件は画面で選んで作ることもできる
- 元の XML や Java の記述を、ファイルの行番号付きで表示する。読み込んだファイルを左端に一覧にし（SQL を書いたファイルは印で見分けられる）、ファイルの全体も表示する
- 文を呼び出している Java のコードを探し、呼び出しの見つからない文を絞り込む。呼び出し元を API やスケジュールなどの入口までさかのぼり、影響範囲を表示する。呼び出し元のソースを画面に表示し、語が出てくる行やメソッドの定義をたどれる。文から入口まで、経路の上のメソッドのコードを順に並べて読める
- SQL に残った `${...}` に入る値を、呼び出し元のソースから読み取って表示する。呼び出し元が引数をそのまま渡しているときは、さらに上の呼び出し元へさかのぼる
- 検索結果、CRUD 表、列の使われ方の表を CSV に出力する（Excel で開ける UTF-8）

## 対応する MyBatis の書き方

### mapper XML

| 書き方 | 扱い |
|---|---|
| `<include>` | 参照先の `<sql>` に置き換える。別の mapper の `<sql>`、入れ子の include、`<property>` による `${...}` の置き換えにも対応する。`${...}` は MyBatis と同じく、参照先の中の要素の属性（`<trim prefix="${kw}">` や `<foreach open="${open}">` など）でも置き換える。入れ子の include の refid も MyBatis と同じく文のある mapper の namespace で探す。参照元の `<sql>` の namespace でしか見つからないときは、SQL を表示したうえで警告する（MyBatis では実行するとエラーになる） |
| `<if>`、`<choose>` / `<when>` / `<otherwise>` | すべての分岐を残す。`<choose>` の外に書いた `<when>` と `<otherwise>` は mapper XML では警告する（MyBatis は mapper XML を DTD で検証するので、実行するとエラーになる）。`<script>` の中では MyBatis と同じく、`<when>` を `<if>` と同じに扱う |
| `<where>`、`<set>`、`<trim>` | `<where>` は先頭の `AND` / `OR` を、`<set>` は先頭と末尾の `,` を、`<trim>` は `prefixOverrides` と `suffixOverrides` に書いたものを、MyBatis と同じ規則で取り除く。`AND(` のように後ろに空白の無い `AND` は MyBatis でも取り除かれないので、警告する。MyBatis はこの中の部品（テキストや `<if>` の中身）を空白を入れずにつなげるので、`<if test="a">x = 1</if><if test="b">AND y = 2</if>` は `x = 1AND y = 2` になる。このように語がつながるところは、MyBatis と同じに展開して警告する |
| `<foreach>` | 中身を 1 回分だけ展開し、`open` と `close` を付ける |
| `<bind>`、`<selectKey>` | 条件のコメントとして表示する。`<selectKey>` の SQL も検索の対象にし、そのテーブルと列を文のテーブルと列に含める |
| `<![CDATA[ ]]>`、`&lt;` などの文字参照 | 元の文字に戻す |
| `databaseId` | 同じ id の文を databaseId ごとに別の文として読む。include の参照先も、MyBatis と同じく、文と同じ databaseId の `<sql>`、databaseId の無い `<sql>` の順に選ぶ |
| `lang` 属性、`statementType="CALLABLE"` | 文の注意として表示する。JDBC の書き方の `{call proc(?)}` と `{? = call fn(?)}` も構文解析する。プロシージャの中で使うテーブルは分からない |
| ストアドプロシージャと、FROM や JOIN に書いた関数（`CALL p(?)`、`EXEC p ?`、`TABLE(f(?))`、`FROM f(?)`） | 呼んでいるプロシージャと関数の名前を、文の注意として表示する。その中で使うテーブルと列は分からない。配列や JSON、連番を行にする組み込みの関数（`unnest`、`json_table`、`generate_series` など）は、ほかのテーブルを読まないので表示しない |
| 上のどれでもない要素（`<b>` など） | 要素の中の文字だけを SQL に使い、警告する（MyBatis では実行するとエラーになる） |

### `${...}` の値

MyBatis と同じく、次の値で `${...}` を置き換えます。値の分からない `${...}` はそのまま残します。

- mybatis-config.xml の `<properties>`。子の `<property>` を読んだあと、`resource` か `url` で指定したファイルを読む。実行時のクラスパスは分からないので、ファイルは読み込むフォルダの中から、パスの末尾が一致するものを探す
- Spring Boot の application.properties と application.yml（application-dev.yml なども含む）の `mybatis.configuration-properties.*`。`configurationProperties` のような書き方の違いもSpring と同じく同じ名前として読む。YAML は入れ子のマップと 1 行に書いた値だけを読み、リストの中や、`|` で複数行に書いた値は読まない
- Spring の XML の設定ファイルで、`SqlSessionFactoryBean` の `configurationProperties` に `<props>`、`<map>`、`<value>` で書いた値
- Spring で渡した値（上の 2 つ）と mybatis-config.xml の値で同じ名前があるときは、MyBatis と同じく Spring で渡した値を使う
- include の `<property>`
- `org.apache.ibatis.parsing.PropertyParser.enable-default-value` が `true` のときは、`${名前:既定値}` の既定値

### Java のアノテーション

`org.apache.ibatis.annotations` を import しているか、そのアノテーションを `@org.apache.ibatis.annotations.Select` のように完全な名前で書いた Java のソースを読みます。namespace はインターフェースの完全な名前、id はメソッド名になります。クラスの中に書いたインターフェースの namespace は、MyBatis と同じく `com.example.Outer$InnerMapper` のように `$` でつないだ名前になります。

| 書き方 | 扱い |
|---|---|
| `@Select` / `@Insert` / `@Update` / `@Delete` | 値の配列は MyBatis と同じく空白でつなぐ。文字列の連結、テキストブロック、同じクラスやほかのクラスの定数、static import した定数の値を使う |
| `<script>` で始まる値 | mapper XML と同じ動的 SQL として展開する。`<include>` は MyBatis では使えない（実行するとエラーになる）ので、参照先を展開して表示したうえで警告する |
| `databaseId`、`@Select.List` など | databaseId ごとに別の文として読む |
| `@SelectKey` | 条件のコメントとして表示する。`<selectKey>` と同じく、その SQL も検索とテーブルと列の対象にする |
| `@SelectProvider` などの Provider | Provider クラスのメソッドのソースから SQL を推定する（次の節） |

### Provider の SQL の推定

Provider のメソッドは実行しないで、ソースを読んで SQL を組み立てます。メソッドは MyBatis と同じく、`method` で指定した名前、指定が無ければ `provideSql`（Provider が `ProviderMethodResolver` を実装していれば mapper のメソッドと同じ名前）で、Provider の親クラスから受け継いだメソッドも含めて探します。`method` を指定せず `provideSql` も無いときは、mapper のメソッドと同じ名前のメソッドがあれば、そのメソッドから推定した SQL を表示し、MyBatis では実行するとエラーになることを「注意」に表示します。

- SQL ビルダー（`new SQL() {{ SELECT(...); FROM(...); }}` や `new SQL().SELECT(...).FROM(...)`）は、呼び出しを書いた順に集めて、MyBatis と同じ形の SQL にする
- 副問い合わせを別の `new SQL()` で組み立てて引数に渡した SQL も、MyBatis と同じ形にする（変数に入れてから渡したものを含む）。SQL ビルダーを引数に渡すメソッド（`addConditions(sql, p)` のような、共通の条件を足すメソッド）の中の呼び出しも、呼んだ位置に入れる。SQL ビルダーを返すメソッド（`SqlParts.base("users").WHERE(...)` の `base`）の中の呼び出しも、同じように入れる
- 文字列の組み立ては、`+` による連結、`+=`、`StringBuilder#append`、`StringJoiner#add`、`String.join`（`List.of` や `Arrays.asList` で並べた値を含む）、`String.format`、メソッドの戻り値を追う。メソッドに渡した値（`build("users")` の `"users"`）は、そのメソッドの引数の値として使う
- 追うメソッドは同じクラスと外側のクラス、親クラスのメソッド、static import したメソッド、`SqlUtils.where(...)` のように型の名前で呼ぶほかのクラスの static メソッド。変数に入れたオブジェクトのメソッド（`helper.where()`）は追わない。親クラスのメソッドの中で呼ぶ `table()` のようなメソッドは、Java と同じく、Provider に指定したクラスで上書きしたものを使う
- `if` の中で足す句もすべて含める
- 三項演算子（`条件 ? a : b`）は、条件が成り立つ側（`a`）の値を使う
- enum の定数の `name()` と `final` のフィールド（`Sort.NAME.column`、`Sort.NAME.getColumn()`）は、[`${...}` に入る値](#-に入る値)と同じ規則で値を読む。enum の定数を入れたローカル変数（`Sort sort = Sort.NAME;` の `sort.column`。`var` で宣言したものを含む）も読む。値を 1 つに決めるので、あとで別の値を入れる変数は `${式}` の形で残す
- メソッドの引数のように、ソースから値が決まらない部分は `${式}` の形で残す

## 起動と終了

Java 17 以降が必要です。

### 起動する

`start.bat` をダブルクリックすると、既定のブラウザで画面が開きます。タスクトレイにもアイコンが出ます。

- `start.bat` は、環境変数 `JAVA_HOME` の Java、PATH の上の Java の順に探し、バージョンが 17 以降の最初の Java で起動する。`JAVA_HOME` が Java 8 を指していても、PATH に Java 17 以降があれば起動できる
- 前回読み込んだフォルダは起動時に自動で読み込む
- すでに起動しているときに `start.bat` をもう一度実行すると、新しくは起動せず、動いているアプリの画面を開く
- ブラウザのタブを閉じても、アプリは終了しない。画面を開き直すときは、タスクトレイのアイコンをダブルクリックするか、`start.bat` をもう一度実行する

jar を直接起動することもできます。`start.bat` と jar のどちらも引数にフォルダを渡すと、そのフォルダを読み込んで画面を開きます。

```powershell
javaw -jar mybatis-sql-search.jar C:\work\app
```

Java 17 より古い Java で jar を起動すると、必要な Java のバージョンを知らせるダイアログを出して終了します。

### 終了する

画面右上の「終了」を押すか、タスクトレイのアイコンを右クリックして「終了」を選びます。

`stop.bat` を実行しても、画面の「終了」と同じ手順で終了します。アプリのプロセスが終わるまで待ってから戻るので、続けて `build.bat` を実行しても jar を上書きできます。起動していなければ、そのことを表示して何もしません。Java を探す順は `start.bat` と同じです。

## 使い方

1. 上の欄に、mapper XML や mapper の Java のソースがあるフォルダのパスを入れて「読み込み」を押す。「参照…」を押すと、フォルダを選ぶダイアログが開く。エクスプローラーの「パスのコピー」で付く前後の `"` は、付けたままでよい
2. 検索欄に語を入力すると、入力に合わせて一覧が絞り込まれる。一覧には文の id と mapper のクラス名、SQL の中で一致した箇所の前後、文が使うテーブルと操作を表示する。一致する文が無いときは、文の種類の絞り込みや「単語単位」のように、変えると見つかるかもしれない指定と、それを変えて探すボタンを表示する
3. 一覧で文を選ぶと、右に展開した SQL を表示し、一致した箇所に色を付ける。右上の ▲ ▼ で一致した箇所を順に移動できる

画面のボタンやチェックボックスにマウスを乗せてしばらく待つと、その説明を表示します。タッチ操作では表示しません。

### 画面の案内と右クリックのメニュー

一覧と詳細の上に、その画面で分かることと、どこを押すと何をするかを短く書いています。慣れたら「隠す」で隠せます。「検索の書き方」の画面の「画面の案内を表示する」を押すと、また表示します。

押せる所にマウスを乗せると、画面の下の帯に「クリック: この文の SQL を表示する ／ ダブルクリック: ファイルを開く ／ 右クリック: 文 UserMapper.findById のメニュー」のように、その場所でできる操作を表示します。

テーブル、列、文、呼び出し元、メソッド、`${...}` の値、ファイル、フォルダ、コードの語を右クリックすると、押した物に合わせた操作のメニューを出します。左クリックと同じ操作は太字にして「クリック」と添えます。絞り込みの項目には検索欄に足す条件（`update:users` など）を添えます。

| 右クリックした所 | おもな操作 |
|---|---|
| テーブル（一覧と詳細の札、CRUD 表） | そのテーブルを使う文、読む文、更新する文などに絞り込む。その文を除く。列の使われ方の表や CRUD 表で見る。名前をコピーする |
| 列（詳細の「参照する列」、列の使われ方の表） | その列を使う文、句ごとにその列を書いた文に絞り込む。その文を除く。列の使われ方の表で見る。名前をコピーする |
| 文（一覧の行、影響範囲の文） | SQL かファイルの全体を表示する。エディタかエクスプローラーで開く。同じファイルの文に絞り込む。namespace.id をコピーする |
| 呼び出し元、影響範囲のメソッド | 「ソース」のタブに表示する。エディタで開く。名前か、パスと行をコピーする |
| `${...}` の値（一覧の札、詳細の「${...} の値」の行） | 呼び出し元ごとの値を表示する。呼び出しの行を「ソース」のタブに表示する。値、名前、渡している式をコピーする |
| ファイルとフォルダ（左端の一覧） | 表示する。エディタで開く。その下の文に絞り込む。その文を除く。パスをコピーする |
| 「ソース」のタブの語 | 語に色を付ける。定義に移る。その語を含む文を検索する。語をコピーする |
| 「SQL」のタブの語 | 詳細のテーブルや列の名前なら、そのテーブルや列のメニューを出す。ほかの語では、その語を含む文を検索するか、語をコピーする |

文字を選んでから右クリックすると、選んだ文字のコピーと検索をメニューの先頭に並べます。入力欄の上と、Shift を押しながら右クリックしたときは、ブラウザのメニューを出します。

### 並べ方と大きく表示

右上の「上下に並べる」を押すと、SQL の一覧を上に、詳細（「SQL」「呼び出しの流れ」「ソース」のタブ）を下に並べます。「左右に並べる」を押すと、元の並べ方に戻ります。選んだ並べ方は次に開いたときも使います。上下に並べているときは、この説明の「右の欄」は下の欄のことです。一覧と詳細のあいだの線をドラッグすると、それぞれの大きさを変えられます。

詳細のタブの右端の「大きく表示」を押すと、詳細を画面の手前に大きく表示します。語の色付け、定義に移る操作、右クリックのメニューは、大きく表示しているときも使えます。「閉じる」か Esc を押すと、元の場所に戻ります（「ソース」のタブで語に色を付けているときは、Esc で色付けだけをやめます）。テーブルや列で絞り込む操作をすると、絞り込んだ一覧が見えるように閉じます。ファイル、文、呼び出し元、メソッドの右クリックのメニューにも、大きく表示する項目があります。

### 検索の書き方

| 入力の例 | 探す文 |
|---|---|
| `users email` | `users` と `email` の両方を含む文 |
| `"order by u.id"` | 空白を含む語句 `order by u.id` を含む文。閉じていない `"` は無いものとして探す |
| `users -delete` | `users` を含み、`delete` を含まない文 |
| `a.id=b.id` | `a.id=b.id` を含む文。`a.id = b.id` のように記号の前後に空白がある文も見つかる |

SQL の中の改行や連続する空白は 1 つの空白として扱うので、改行をまたぐ語句も見つかります。検索の対象は条件のコメントを除いた SQL です。

### 絞り込みの条件

「名前:値」の形の語で、構文解析の結果から文を絞り込みます。検索語と組み合わせられ、先頭に `-` を付けると条件に合わない文を探します。値の中の `*` と `?` はワイルドカードで、`|` は「または」の区切りです。正規表現の検索では入力の全体を正規表現として扱うので、この条件は使えません。

条件を 2 つ以上書くと、すべての条件に合う文だけを残します。「すべての語」と「いずれかの語」の切り替えで変わるのは、検索語の組み合わせ方だけです。

| 入力の例 | 探す文 |
|---|---|
| `table:users` | テーブル `users` を使う文。`sales.users` のようにスキーマを付けた名前も含む。`FROM ${table}` のようにテーブル名を `${...}` で受け取る文は、呼び出し元が `${...}` に渡す値（[`${...}` に入る値](#-に入る値)）のテーブルを使う文としても探す。`select:` などの操作を付けた条件と CRUD 表も同じ |
| `select:users`、`insert:users`、`update:users`、`delete:users` | `users` を読む・行を作る・更新する・削除する文。副問い合わせで読む文も `select:` に含む。`ON DUPLICATE KEY UPDATE` や `ON CONFLICT ... DO UPDATE` を書いた INSERT は `update:` にも含む。MERGE は WHEN に書いた操作（UPDATE、INSERT、DELETE）で数える。`SELECT ... INTO new_t` と `CREATE TABLE ... AS SELECT` で作るテーブルは `insert:`、`TRUNCATE`、`DROP TABLE`、`DROP VIEW` のテーブルは `delete:` に含む。`DROP INDEX` の索引の名前はテーブルにしない |
| `col:email`、`col:users.email` | 列 `email` を参照する文。`col:users.*` は `users` のどれかの列を参照する文。`users.email` のようにテーブルを書くと、`SELECT *` や列を書かない `INSERT` で `users` のすべての列を読み書きする文も含む |
| `where:users.email`、`join:orders.user_id` | WHERE に `users.email` を書いた文、JOIN の ON か USING に `orders.user_id` を書いた文 |
| `cond:users.email` | WHERE・JOIN・HAVING のどれかに `users.email` を書いた文 |
| `selcol:`、`group:`、`having:`、`order:`、`set:`、`value:` | SELECT の列の並び、GROUP BY、HAVING、ORDER BY、値を書き込む列（UPDATE の SET の左辺と INSERT の列の並び）、書き込む値の式（SET の右辺と VALUES）に列を書いた文 |
| `col@where,order:users.id` | WHERE か ORDER BY に `users.id` を書いた文。`@` のあとに句の名前を `,` で区切って並べる |
| `table:users\|accounts` | `users` か `accounts` を使う文 |
| `source:xml`、`source:annotation`、`source:provider`、`source:java` | mapper XML の文、アノテーションの文、Provider の文、Java に書いたすべての文 |
| `db:mysql`、`db:none` | databaseId が `mysql` の文、databaseId の無い文 |
| `parse:ng` | 構文解析できなかった文 |
| `called:no`、`called:yes` | Java のコードに呼び出し元が見つからない文、見つかった文 |
| `file:com/example/UserMapper.xml`、`file:com/example` | そのファイルの文、そのフォルダの下のファイルの文。読み込んだフォルダからのパスで書く。`file:*User*` のように `*` も使える |

### 検索欄のまわりの項目

検索欄に絞り込みの条件があると、検索欄のすぐ下に「users テーブルを更新する文」のような説明を条件ごとに並べます。説明を押すと「条件を組み立てる」が開き、× を押すと検索欄からその条件を消します。

その下の行の左側は検索語の探し方、右側は一覧に出す文の種類の指定です。

- すべての語 / いずれかの語 / 正規表現: 正規表現は Java の書き方で書く
- 大文字・小文字を区別: 既定では区別しない
- 単語単位: `users` で探したとき、`app_users` や `user_roles` には一致させない
- ID・ファイル名も検索: SQL に加えて、`namespace.id` とファイルのパスも検索の対象にする
- SELECT / INSERT / UPDATE / DELETE: クリックで種類ごとに含めるかを切り替える。Ctrl を押しながらクリックすると、その種類だけにする。数字は種類で絞り込む前の一致件数を表す

検索の条件は URL の `#` 以降に入るので、ブラウザのブックマークに登録しておくと、同じ条件ですぐに検索できます。

### テーブル（CRUD）の表

一覧の上の「テーブル（CRUD）」を押すと、検索に一致した文が使うテーブルの表に切り替わります。C / R / U / D の列はそのテーブルを作る・読む・更新する・削除する文の数です。数を押すと `update:users` のような条件を検索欄に足して、SQL の一覧に戻ります。列の見出しを押すと並び順が変わります。

### 列の使われ方の表

一覧の上の「列の使われ方」を押すと、検索に一致した文が使う列の表に切り替わります。SELECT・JOIN・WHERE などの列の数字は、その句にその列を書いた文の数です。数を押すと `where:users.email` のような条件を検索欄に足して、SQL の一覧に戻ります。

- 表の上の欄にテーブルの名前を入れると、そのテーブルの列だけを表示する
- 「?.列」は、どのテーブルの列かが決まらない列（FROM と JOIN にテーブルなどを 2 つ以上書いた SELECT で、テーブルを付けずに書いた列など）
- 「テーブル.*」は、`SELECT *` や列を書かない `INSERT` で、テーブルのすべての列を読み書きすることを表す。JOIN した文の `SELECT *` はテーブルごとに数え、`COUNT(*)` と EXISTS の中の `SELECT *` は数えない。この行の数を押して足す `selcol:users.*` のような条件は、そのテーブルの列を名前で書いた文にも一致するので、一覧の件数が表の数より多くなることがある
- 見出しの GROUP は GROUP BY、ORDER は ORDER BY のこと
- ORDER BY と GROUP BY に SELECT で付けた別名（`SELECT u.name AS n ... ORDER BY n`）や項目の番号（`ORDER BY 2`）を書いたときは、その項目に書いた列（`users.name`）を ORDER BY や GROUP BY の列として数える。UNION などの最後の ORDER BY は、最初の SELECT の項目の名前や別名、番号で何番目の項目かを決め、それぞれの SELECT の同じ番目の項目の列として数える
- ウィンドウ関数の `OVER (PARTITION BY ... ORDER BY ...)`、`WINDOW w AS (...)`、`STRING_AGG(x, ',' ORDER BY y)` や `WITHIN GROUP (ORDER BY ...)` のような集計関数の中の ORDER BY、`FILTER (WHERE ...)` に書いた列は、その関数を書いた句（多くは SELECT）の列として数える
- `JOIN ... USING (user_id)` の列は結合する両方のテーブルの列（`users.user_id` と `orders.user_id`）として数える。左に FROM と JOIN でテーブルを 2 つ以上書いたときは、右のテーブルの列と「?.列」にする

たとえば、検索欄を空にしてテーブルの欄に `users` を入れると、`users` のどの列が、いくつの文の WHERE や JOIN に出てくるかが分かります。

### CSV に出力

一覧の上の「CSV に出力」は表示している一覧に合わせて出力します。SQL の一覧では検索に一致した文を、一覧の並び順で出力します。CRUD 表と列の使われ方の表では、表の上の欄での絞り込みと、見出しで選んだ並び順のまま、表の行をすべて出力します。影響範囲ではまず入口から文までの呼び出しの経路ごとに 1 行を出力し（区分「入口からの経路」）、そのあとに「文から呼び出し元へ」の木の節ごとに 1 行を出力します（区分「文から呼び出し元へ」）。木の行には文から何段目の呼び出し元か、そのメソッドで呼び出している行、そのメソッドから文までの経路を書きます。「行」の列は、経路の行ではメソッドを宣言した行、木の行では呼び出している行です。

`=`、`+`、`-`、`@` で始まる値は Excel で開いたときに数式として扱われないように、先頭に `'` を付けます。

### 呼び出し元

文の詳細に、その文を呼び出している Java のコード（ファイル、行、メソッド）を表示します。呼び出し元を押すと、右の欄の「ソース」のタブにそのファイルを色付けして表示し、呼び出している行に移ります（[ソースのタブ](#ソースのタブ)）。検索欄に `called:no` と書くと、呼び出しの見つからない文に絞り込めます。絞り込むと、一覧の上に、使われていないとは限らないことの注意を表示します。

見つけるのは、次の 2 つの書き方です。

- mapper インターフェースの型の変数、フィールド、引数からのメソッド呼び出しとメソッド参照（`userMapper.findById(id)`、`session.getMapper(UserMapper.class).findById(id)`、`ids.stream().map(userMapper::findById)`）。次の式が返す mapper からの呼び出しも含む
  - 同じクラスか親クラスのメソッドとフィールド（`getUserMapper().findById(id)`、`super.userMapper.findById(id)`）
  - 引数に渡したクラスの型を返すメソッド。`getMapper` と Spring の `getBean` のほか、読み込んだフォルダの中で `<T> T bean(Class<T> type)` のように書いたメソッドも読む（`SpringUtils.getBean(UserMapper.class).findById(id)`、`Beans.get(UserMapper.class).findById(id)`）
  - 渡した値と同じ型を返すメソッド。読み込んだフォルダの中で `<T> T getAopProxy(T invoker)` のように書いたメソッドの戻り値は、渡した値の型にする（RuoYi の `SpringUtils.getAopProxy(this).selectUserList(user)`）
  - ほかのクラスのフィールド、メソッド、レコードの成分、static のメソッドと定数（`holder.userMapper.findById(id)`、`deps.userMapper().findById(id)`、`Mappers.user().findById(id)`）。メソッドの戻り値をつないだ式（`Bootstrap.getInstance().getUserMapper().findById(id)`）も、それぞれのメソッドを宣言した戻り値の型でたどる
  - `List<UserMapper>` の `get(0)` や、`Optional<UserMapper>` の `orElseThrow()` のように、入れ物から取り出した要素
  - mapper インターフェースの default メソッドから、同じ mapper の文を呼ぶ呼び出しとメソッド参照（`update(m)`、`this.insert(m)`、MyBatis Dynamic SQL の `MyBatis3Utils.selectList(this::selectMany, ...)`）
- SqlSession のメソッドに文の id を文字列で渡す呼び出し（`session.selectList("com.example.UserMapper.findAll")`）。定数や、宣言で値を入れたローカル変数を `+` でつないだ文の id（`NS + "findAll"`）も読む。`UserMapper.class.getName() + ".findAll"`、`String.format("%s.findAll", NS)`、`String.join`、`StringBuilder` で組み立てた id も読む。`getName()` と `getTypeName()` は、MyBatis の namespace と同じく、クラスの中のインターフェースを `$` でつないだ名前（`com.example.Outer$InnerMapper`）にする。条件演算子で選ぶ id は、id の一部を選ぶもの（`NS + (admin ? "findAll" : "findMine")`）も含めて、どちらの id も呼び出すものとする。namespace を省いた id（`session.selectList("findAll")`）は、MyBatis と同じく、その id の文が読み込んだ mapper の中に 1 つだけのときに結び付ける
  - 引数の文字列を文の id として SqlSession に渡すメソッド（`public List<?> list(String id, Object p) { return session.selectList(id, p); }` のような共通の DAO）を呼ぶ呼び出しも、SqlSession の呼び出しと同じに読む（`commonDao.list("com.example.UserMapper.findAll", p)`）。そのメソッドをさらに包んだメソッドも 5 段まで読む
  - id の前に namespace を付けて渡す DAO（`session.selectList(namespace + "." + id, p)`）では、呼び出した DAO の型から namespace の値を探し、その mapper の文の呼び出しにする（`orderDao.list("findByUser", p)` なら `OrderMapper.findByUser`）。namespace の値として読むのは、フィールドの初期値、子クラスが `super(session, "com.example.OrderMapper")` や `super(session, OrderMapper.class.getName())` で渡す値、子クラスが `super(OrderMapper.class)` で渡した型を親クラスが `mapper.getName()` で namespace にする値、子クラスのメソッドが返す値（`protected String namespace() { return "com.example.OrderMapper"; }`）、定数。id を組み立てる同じクラスのメソッド（`session.selectList(statement(id), p)` の `statement(id)` が `namespace() + "." + id` を返す）も読む。`JdbcTemplate` や Hibernate の `Session` のように、import から MyBatis ではないと分かる型の同じ名前のメソッド（`update` など）に渡すメソッドは、共通の DAO としない
  - namespace の値が決まらないとき（親クラスの型の変数 `BaseDao dao` からの呼び出しや、setter や設定ファイルで namespace を入れる DAO）は、漏れを防ぐため、その id で終わる文をすべて呼び出し先の候補にし、「namespace 不明」の印を付ける。印の付いた呼び出しはその文を呼ぶとは限らない。`called:no` の絞り込みでは印の付いた呼び出しも呼び出しとして数える

型を厳密には調べず、変数を宣言した型の名前と import から mapper を決めます。同じ単純名の型がいくつもあるときは、Java と同じく、名指しの import（`import a.UserMapper;`）、同じパッケージ、`*` の import の順に探して決めます。static import も名指しのものを `*` のものより先に見ます。`var` で宣言した変数の型は、`getMapper(UserMapper.class)`、Spring の `getBean(UserMapper.class)`、引数に渡したクラスの型を返すメソッドの引数から決めます。`var m = userMapper;` のようにほかの変数やフィールドを入れた変数はその変数の宣言の型にし、`for (var m : mappers)` の `m` は `mappers` の型引数か配列の要素の型にします。`var m = holder.mapper();` のように、メソッドの戻り値などのほかの式を入れた変数は、その式の型にします。`o instanceof UserMapper m` や `case UserMapper m ->` のパターンの変数は書いた型にし、配列の要素（`mappers[0]`）は配列の要素の型、条件演算子（`(admin ? adminMapper : userMapper)`）は型の分かる方の型にします。型を書かないラムダの引数（`(var m) ->` を含む）は、`mappers.forEach(m -> m.findById(1))` の `List<UserMapper> mappers` のように、変数の型引数の型にします。`Consumer<UserMapper> c = m -> ...` のように関数型の変数に入れるラムダと、`execute(UserMapper.class, m -> ...)` のように型の `.class` と一緒にメソッドに渡すラムダも、その型にします。MyBatis-Plus の `ServiceImpl<UserMapper, User>` のように、親クラスの型引数に mapper を 1 つ書いたクラスでは、宣言の見えない `baseMapper` や `getBaseMapper()` からの呼び出しを、その mapper の呼び出しとします。mapper と同じ名前のほかのクラス（MapStruct の `UserMapper` など）を import しているファイルと、そのクラスと同じパッケージのファイルの呼び出しは数えません。mapper インターフェースを継承したインターフェース（`interface UserMapper extends BaseMapper<User>`）からの呼び出しは、MyBatis と同じく継承元の文を呼ぶものとして数えます。逆に、継承元のインターフェースの型の変数（`BaseMapper<?> m` の `m.findById(id)`）や継承元の default メソッドからの呼び出しは、MyBatis が実行時の mapper の namespace から文を探すので、継承元を継承した mapper のうち同じ id の文を持つものすべての呼び出しとして数えます。型変数で宣言した変数（`class AbstractCrudService<M extends BaseMapper<T>, T>` の `M mapper`、`<M extends BaseMapper<?>> void f(M m)` の `m`）も同じに数え、子クラスが型引数を書いていれば（`class ItemService extends AbstractCrudService<ItemMapper, Item>`）、その型引数の mapper だけの呼び出しにします。親クラスで宣言したフィールドは親クラスの宣言から型を決めます。親クラスが読み込んだフォルダの外にあるときは、`userMapper` のような名前から `UserMapper` と推定します。リフレクションや、メソッドの戻り値から id を組み立てて渡す呼び出し（`session.selectList(idOf(type))`）は見つけられないので、`called:no` の文が使われていないとは限りません。SqlSession に渡した id の値が決まらない呼び出しと、型が決まらない式から文の id と同じ名前のメソッドを呼んでいる所は、警告に出します（[警告](#警告)）。

呼び出し元が見つからない文の詳細には、「呼び出し元: Java のコードには見つかりません。」に続けて、見つけられない呼び出し（リフレクション、メソッドの戻り値から組み立てた文の id、Kotlin のソースからの呼び出し）を書いた注意を表示します。「呼び出しの流れ」のタブと、影響範囲の「文から呼び出し元へ」にも、呼び出し元が見つからないときは同じ注意を表示します。

mapper の型の変数から、読み込んだ文に無いメソッドを呼んでいる所（MyBatis-Plus の `BaseMapper` を継承した `userMapper.selectById(id)` など）と、SqlSession に渡した文字列の id で、読み込んだ文に無いものは、「SQL の見つからない mapper の呼び出し」として警告に出します（[警告](#警告)）。MyBatis-Plus の `ServiceImpl<UserMapper, User>` を継承したクラスの `baseMapper.selectById(id)` と `getBaseMapper().selectList(null)`、MyBatis Dynamic SQL の mapper の default メソッドに書いた `this::count`（`CommonCountMapper` の文）も含みます。mapper インターフェースの default メソッド、MyBatis の `@Flush` を付けたメソッド、`toString` のような Object のメソッドの呼び出しは除きます。

resultMap に書いたネストした select（`<association select="...">`、`<collection select="...">`、`<discriminator>` の `<case select="...">`、`<constructor>` の `<arg select="...">`、Java の `@One(select = ...)`、`@Many(select = ...)`、`@Arg(select = ...)`）で実行する文には、その resultMap を使う文の呼び出し元も表示します。`extends` で継承した resultMap と、`<association resultMap="...">` や Java の `@Many(resultMap = ...)` のように入れ子にした resultMap の中の select も読みます。resultMap を使う文とは、`resultMap` 属性か Java の `@ResultMap` でその resultMap を指定した文のことです（Java の `@Results(id = "...")` で名前を付けた resultMap を含む）。この呼び出し元には、コードが呼ぶ文を「UserMapper.findUserWithRoles（resultMap）」のような印で添えます。`called:no` の絞り込みでも、この呼び出し元を数えます。

ここまでの書き方で見つけた呼び出しに加えて、影響範囲と同じ呼び出しの木で見つけた呼び出しも表示します。呼び出し元の検索と呼び出しの木は型の決め方が少し違うので、呼び出しの木だけが見つける呼び出しもあります。そのため、詳細の呼び出し元は「呼び出しの流れ」のタブや影響範囲の「文から呼び出し元へ」の 1 段目と同じになります。文を選んだときに呼び出しの木ができていなければ作り始め、作り終えたら呼び出し元に足します。`called:no` の絞り込みでは呼び出しの木で見つけた呼び出しを数えません。

### 呼び出しの流れ

右の欄の「呼び出しの流れ」のタブでは、一覧で選んだ文を呼び出しているメソッドのコードを表示します。その下に、そのメソッドの呼び出し元のコード、さらにその呼び出し元のコードと、呼び出し元をさかのぼりながら並べます。影響範囲の画面はメソッドの名前で経路をたどるのに対して、このタブでは経路の上のメソッドのコードを続けて読めます。詳細の「呼び出し元」の下のリンクからも開けます。このタブを開いたまま一覧で別の文を選ぶと、その文について表示し直します。

- 上に、文を呼び出している所を並べる。押した所から、呼び出し元をさかのぼる
- いちばん上の行に、開いた段を入口から文までの順に「CrudController.show → AbstractCrudService.get → UserMapper.findById」のように並べる。この行はスクロールしても上に残り、名前を押すとその段に移る。さらに上に呼び出し元があって開いていないときは、行の先頭に「…」を出す
- 段ごとに、メソッドの全体を色付けして表示し、上の段のメソッド（1 段目では文）を呼んでいる行に印を付け、呼んでいるメソッドや文の名前に色を付ける。300 行を超えるメソッドは呼び出しの行の前後だけを表示する
- 段の下に呼び出し元の候補を並べる。押した候補のメソッドを、次の段に表示する。呼び出し元が 1 つだけのときは、続けて次の段を開く（20 段まで）。すでに開いたメソッドの候補には「（くり返し）」と書く
- API などの入口のメソッドでは入口の種類とパスを表示する。呼び出し元の見つからない private のメソッドには、影響範囲と同じ「private」の印を付ける
- メソッドの名前を押すと、右の欄の「ソース」のタブにそのメソッドを表示する。右上のファイル名と行を押すと、その行を表示する

呼び出し元は影響範囲と同じ解析で探すので、実装が複数あるインターフェースからの呼び出しには「実装 2 個」のような印を付けます。はじめて開くときは、Java のソースの解析に時間がかかります。1 つのメソッドについて並べる呼び出し元の候補は 100 個までです。

### `${...}` に入る値

SQL に `${...}` が残った文では、mapper のメソッドの呼び出し元が渡す値をソースから読み取り、文の一覧と詳細の欄に表示します。テーブル名や並べ替えの列を `${...}` で受け取る mapper で、どの値が入るかを調べるときに使います。

- 文の一覧: 行の下に `${table} = sales | sales_archive` のような札を出す。札を押すと、詳細の欄の「${...} の値」に移る。値の決まらない呼び出し元もあるときは「不明あり」を添え、どの呼び出し元でも値が決まらなければ「不明」と出す
- 詳細の欄の「${...} の値」: 変数ごとに、値を受け取る mapper のメソッドの引数と、呼び出し元ごとの値を並べる。行を押すと、ソースのタブでその呼び出しを表示する。定数を渡している行には定数を宣言した行に移るボタンを出す。値が決まらない行にはその理由を出す
- 呼び出し元をさかのぼる: 呼び出し元のメソッドが自分の引数をそのまま渡しているときは、「呼び出し元をさかのぼる」を押すと、そのメソッドの呼び出し元が渡す値を表示する。押すたびに 1 段ずつさかのぼる。呼び出し元の無いメソッドが API などの入口なら、そのことを表示する
- 文の一覧の札には 6 段までさかのぼって見つけた値も含める。さかのぼるときは影響範囲と同じ呼び出しの木を使う。木を作り終えるまでは札の横に「さかのぼり中…」と出す
- `<select>${sql}</select>` のように SQL の全体を `${...}` で受け取る文は、呼び出し元が渡す SQL（文字列や定数で値が決まるもの）から、文のテーブルと列を取り出す。検索とテーブルの絞り込みもその SQL で行い、そのことを詳細の「注意」に書く。値の決まらない呼び出し元が渡す SQL は含まない

`${名前}` と mapper のメソッドの引数は MyBatis と同じ規則で結び付けます。

- `@Param` を付けた引数は `@Param` の名前で、付けない引数は引数名（`-parameters` を付けてコンパイルしたときの名前）で結び付ける。`param1`、`param2` … の名前でも結び付ける
- `@Param` を付けない引数が 1 つだけで、その型が `String` や数のような値の型なら、`${...}` の名前に関係なくその引数の値を使う。SqlSession のメソッドに文の id と一緒に渡す値も同じ
- Provider の文で、Provider のメソッドの引数が `${式}` として残ったものは、Provider のメソッドの引数の名前（`@Param` の名前か引数名）で、mapper のメソッドの引数に結び付ける

値として読むのは、次の式です。推測はしないので、ここに無い式は「値が決まらない」と表示します。

- 文字列、数、真偽値のリテラル。`null` は、MyBatis と同じく空の文字列になる
- `final` のフィールドの定数（同じクラス、ほかのクラス、static import、インターフェースの定数）と、enum の定数
- それらを `+` でつないだ式、`toUpperCase()` などの文字列のメソッド、`String.format`（書式の `%s` と `%d`）、enum の `name()`。enum の型の変数の `kind.name()` はその enum のすべての定数を値の候補にする
- enum の定数の `final` のフィールド（`Sort.NAME.column`）と、フィールドを返すだけのメソッド（`Sort.NAME.getColumn()`。Lombok の `@Getter` が作るものを含む）。値はフィールドの初期値か、コンストラクターでフィールドに入れる引数に定数が渡す値（`NAME("name")` の `"name"`）を使う。enum の型の変数（`sort.getColumn()`）は、すべての定数の値を候補にする。`var sort = Sort.NAME;` のように型を書かない変数も初期値の enum の型の変数として読む。定数ごとにメソッドを上書きしているものは、値が決まらないとする
- 条件演算子（`条件 ? a : b`）と switch 式。すべての値が決まるときは、すべてを値の候補にする
- ローカル変数。呼び出しの前に必ず通るところで最後に入れた値を使い、そのあとに `if` などの中で入れた値も候補にする（`if` と `else` で入れたなら両方）。`+=` などで値を足す変数は値が決まらないとする
- 同じクラスの `private`、`static`、`final` のメソッドの戻り値。`return` に書いた値がすべて決まるときは、すべてを値の候補にする

Map や Entity を渡すときは、`${orderBy}` に Map のキー `orderBy` の値を、`${sortColumn}` や `${cond.sortColumn}` に Entity のプロパティ `sortColumn` の値を使います。値は mapper を呼ぶメソッドの中で入れたものを読みます。

- `Map.of("orderBy", "name")`、`Map.ofEntries(...)`、`Collections.singletonMap(...)` で作った Map
- builder で作った Entity（`Cond.builder().sortColumn("name").build()`）
- ローカル変数か引数の Map や Entity に、mapper を呼ぶ前に `put` や setter（`setSortColumn("name")`）で入れた値。mapper の呼び出しを囲むブロックの中で入れた値は、最後に入れたものを使い、そのあとに `if` やループの中で入れた値も候補にする。ループの中で mapper を呼ぶときは、呼び出しのあとで同じループの中で入れた値も候補にする
- 囲むブロックの中で 1 度も入れていなければ、入れなかったときの値も候補にする。入れなかったときの値は、`new HashMap<>()` なら空の文字列、`new Cond()` ならそのクラスのフィールドの初期値（初期値を書いていなければ空の文字列）

次のときは、値が決まらないとします。

- その変数をほかのメソッドやコンストラクターに渡している。変数に値を入れ直している
- `putAll` や `remove` で Map を変えている。キーが変数の `put` を使っている
- Entity の getter がフィールドの値をそのまま返さない。setter が引数をそのままフィールドに入れない（MyBatis は値を getter で読むので、getter で値を変えると SQL に入る値も変わる）
- 入れなかったときの値を使うのに、そのクラスか親のクラスに、中身のある引数の無いコンストラクターか、初期化ブロックがある

キーやプロパティの中の、さらに中の値（`${address.city}`、`${cond.address.city}`）は値をたどりません。

ほかのクラスのメソッドと、子クラスで上書きできるメソッドの戻り値、`final` でないフィールド、メソッド参照での呼び出しは、値をたどりません。

### 影響範囲

一覧の上の「影響範囲」を押すと、検索に一致した文を呼び出している Java のメソッドから、呼び出し元を入口までさかのぼった結果を表示します。テーブルや列を変えるときに、影響する API や処理を調べるのに使います。たとえば検索欄に `update:users` と書くと、`users` を更新する文から、その文を使う API までの経路が分かります。

- 入口は次のメソッド。テストは「テストも入口にする」を選んだときだけ表示する
  - API: `@GetMapping` などを付けたメソッド（クラスの `@RequestMapping` のパスとつないで表示する）、JAX-RS の `@GET` などを付けたメソッド（クラスとメソッドの `@Path` をつなぐ）、サーブレットの `doGet` など
  - 定期実行: `@Scheduled`、Quartz のジョブの `execute(JobExecutionContext)`
  - バッチ: Spring Batch の `Tasklet` の `execute`、`ItemReader`、`ItemProcessor`、`ItemWriter` の `read`、`process`、`write`
  - イベント: `@EventListener`、`@KafkaListener` など
  - 起動時: `@PostConstruct`、`CommandLineRunner` と `ApplicationRunner` の `run`、`InitializingBean` の `afterPropertiesSet`
  - `main`、テスト（`@Test` など）
- 入口を開くと、入口から文までの呼び出しの経路を表示する。経路は文ごとにいちばん短いものを 1 つ表示する。メソッドを押すと、右の欄の「ソース」のタブにそのファイルを表示する。文を押すと、その文を右の欄の「SQL」のタブに表示する
- 経路の右の「コードを読む」を押すと、その経路のメソッドのコードを、右の欄の「呼び出しの流れ」のタブに、文に近いメソッドから順に並べる。呼び出し元が 2 つ以上あるメソッドでも、経路のメソッドを選んで開く
- 「呼び出し元が見つからないメソッド」には、さかのぼった先で呼び出し元が見つからないメソッドを表示する。JSP やほかのモジュールから呼ぶメソッド、リフレクションで呼ぶメソッドなどがここに入る
- 「呼び出し元が見つからないメソッド」のうち、private のメソッドには「private」の印を付け、見出しに「うち private 2」のようにその数を書く。private のメソッドは同じクラスの中からしか呼べないので、呼び出し元が見つからなければ、使われていない可能性が高い。ただし、直列化の `readObject` のように JVM が呼ぶメソッドや、フレームワークがアノテーションを見てリフレクションで呼ぶメソッドは、コードに呼び出しが無くても呼ばれる。Markdown ではメソッドの名前のあとに、CSV では入口の種類の列に「private」と書く（CSV の「文から呼び出し元へ」の行では、印の列に書く）
- 「文から呼び出し元へ」では文から 1 段ずつ呼び出し元を開いてたどれる
- 「Markdown をコピー」を押すと、入口と経路を Markdown でコピーする。「文から呼び出し元へ」の木も入れ子のリストにして入れる。Issue やレビューのコメントに貼れる。呼び出し元が見つからない文の注意と、経路に入っていない呼び出しがあることの注記（[警告](#警告)）も、末尾に「※」で入れる
- Markdown と CSV の「文から呼び出し元へ」では、1 つの文の木に同じメソッドが 2 回目に出てきたときは、そのメソッドの呼び出し元を書かずに「呼び出し元は上と同じ」と書く。行の数は Markdown では 3,000 行まで、CSV では 100,000 行までにする

呼び出し先は「呼び出し元」と同じく、型を厳密には調べず、変数を宣言した型の名前と import から決めます。そのうえで、次のようにたどります。

- インターフェースや親クラスの型の変数からの呼び出しを、実装したクラスや子クラスのメソッドの呼び出しにも数える（`UserService` の変数から `UserServiceImpl` のメソッドへ）。子クラスが親クラスから受け継いだメソッドも数える（`class ItemService extends AbstractCrudService implements CrudService` なら、`CrudService` の変数から `AbstractCrudService` のメソッドへ）。Java と同じく、親クラスのメソッドはインターフェースの default メソッドより先に動き、default メソッドが複数あるときは、ほかの候補のインターフェースを継承した、より具体的なインターフェースのものが動くものとする
- 親クラスで宣言したフィールドの型と、親クラスのメソッドもたどる
- static import したメソッドの呼び出し（`import static com.example.Util.touch;` のあとの `touch(...)`）は、Java と同じく、呼び出したクラスとその親クラスに同じ名前のメソッドが無いときに、import したクラスのメソッドの呼び出しにする
- Spring が Bean を入れるフィールドからの呼び出しは、Spring と同じ順に Bean を選び、その Bean のクラスで動くメソッドだけを呼ぶものとして数える。Bean を入れるフィールドとして見るのは、`@Autowired`、`@Inject`、`@Resource` を付けたフィールドと、Bean のクラスの、static でなく初期値を書いていないフィールド（コンストラクターで受け取るフィールドなど）。コンストラクターの引数を `this.target = mailNotifier;` のように別の名前のフィールドに入れるときは、引数に付けた `@Qualifier` と引数の名前を、そのフィールドの Bean を選ぶのに使う。`@Autowired` などを付けた setter で受け取るフィールドも同じに扱う。Bean ではないクラスのフィールドには、Bean ではない実装も入りうるので、すべての実装を数える
- Bean を選ぶ順は `@Qualifier`、`@Named`、`@Resource` に書いた名前、型の Bean が 1 つだけのときのその Bean、`@Primary` の Bean、フィールドの名前と同じ名前の Bean。名前を書かない `@Resource` はフィールドの名前と同じ名前の Bean を選び、その名前の Bean が無ければ型で選ぶ。Bean として見るのは、次のクラス。型の Bean が 1 つも見つからないときは、すべての実装を数える
  - `@Service` や `@Component` などを付けたクラスと、それらを付けたアノテーション（`@Service` を付けた `@UseCase` など）を付けたクラス
  - `@Bean` のメソッドが返すクラス（戻り値の型と、`return` で返す `new` のクラス）。`@Bean` のメソッドに付けた `@Primary` と `@Qualifier` も読む
  - Spring の XML の設定ファイル（ルート要素が `<beans>` のファイル）の `<bean class="...">` で登録したクラス。`<property name="printer" ref="inkPrinter"/>` で入れる Bean は、そのプロパティの setter が値を入れるフィールドの `@Qualifier` と同じに扱う
- `NotifyService s = new SmsNotifyService()` のように、`new` で作ったクラスが分かる変数からの呼び出しは、宣言の型ではなくそのクラスのメソッドの呼び出しにする。ただし、あとで別のものを代入する変数は宣言の型にする。フィールドで `new` のクラスを使うのは、final か、private でクラスの中で代入しないフィールドだけ。`holder.new Inner()` のように外側のオブジェクトから作る内部クラスは、外側の変数の型の中のクラス（`Holder.Inner`）にする
- `new` で作った Runnable、Callable、Thread、TimerTask のクラスは、作った場所から `run()` や `call()` を呼ぶものとする（`executor.execute(new ExportTask())` など）。Spring の `TransactionCallback` と `TransactionCallbackWithoutResult` のクラスも、作った場所から `doInTransaction(...)` や `doInTransactionWithoutResult(...)` を呼ぶものとする
- メソッドの戻り値からの呼び出し（`getService().find()`、`UserDao.getInstance().find()`、`dao().repo().load()`）は、呼んだメソッドを宣言した戻り値の型で呼び出し先を決める。戻り値の型がフォルダの外の型や型引数（`T`）のときはたどらない。ただし、引数に渡したクラスの型を返すメソッド（`getMapper`、Spring の `getBean`、フォルダの中で `<T> T bean(Class<T> type)` のように書いたメソッド）は、戻り値の型を引数のクラスにする（`Beans.get(UserService.class).find()` なら `UserService` の `find` を呼ぶものとする）。フォルダの中で `<T> T getAopProxy(T invoker)` のように書いた、渡した値と同じ型を返すメソッドは、戻り値の型を渡した値の型にする（`SpringUtils.getAopProxy(this).find()` なら、書いたクラスの `find` を呼ぶものとする）
- resultMap のネストした select で実行する文は、その resultMap を使う文と同じ経路でたどり、経路に「UserMapper.findUserWithRoles（resultMap）」のような印を付ける。Markdown と CSV の経路では文の手前に「→ コードが呼ぶ文の id（resultMap）」を書く
- `publishEvent(new OrderCreated())` のように発行したイベントは、そのクラスか親クラスを受け取るメソッド（`@EventListener`、`@TransactionalEventListener`、`ApplicationListener` の `onApplicationEvent`）を、発行した場所から呼ぶものとする。イベントを受け取るメソッドは入口としても表示する。イベントのクラスがフォルダの中に無いときと、変数の型からイベントのクラスが分からないときは、受け取るメソッドを呼ぶものとはしない
- インターフェースや親クラスの型からの呼び出しのうち、実際に動くメソッドの候補が 2 個以上あるものには「実装 2 個」のような印を付ける。印の付いた呼び出しは、そのメソッドを呼ぶとは限らない。Markdown と CSV の経路には「→（実装 2 個）」と書く
- 呼び出し元の検索で「namespace 不明」の印を付けた呼び出し（[呼び出し元](#呼び出し元)）は、経路と「文から呼び出し元へ」にも同じ印を付ける。Markdown と CSV の経路には「→（namespace 不明）」と書く
- ラムダや無名クラスの中の呼び出しは、それを書いたメソッドからの呼び出しにする。型を書かないラムダの引数は、`notifiers.forEach(n -> n.send())` の `List<NotifyService> notifiers` のように、変数の型引数から型を決める（`stream()` や `filter(...)` をつないだ式と、Map の `forEach((k, v) -> ...)`、`values()`、`keySet()` を含む）。型が分からない引数からの呼び出しはたどらない
- `new` で書いたコンストラクターの呼び出しと、`this(...)`、`super(...)` もたどる。`super.find()` は親クラスのメソッドだけを呼ぶものとして数える
- インターフェースのメソッドに付けたマッピング（OpenAPI Generator で作るインターフェースなど）は、実装したメソッドの入口にする。`@FeignClient` を付けたインターフェースのマッピングは入口にしない。Retrofit の `@GET("users")` のように値を書いた `@GET` も、API を呼ぶ側のものなので入口にしない
- API のパスの先頭にはメソッドを動かすコントローラーの `@RequestMapping`（JAX-RS では `@Path`）のパスを付ける。共通のコントローラーの抽象クラスに書いたマッピングは、それを継承したコントローラーごとのパスを並べる（`GET /items/{id}, /orders/{id}`）
- 呼び出し先のメソッドは名前と引数の数で決める。引数の数が同じオーバーロードは区別しない
- 型変数で宣言した変数（`class BaseCtl<S extends Svc>` の `S service`）からの呼び出しは、子クラスが書いた型引数（`class ACtl extends BaseCtl<ASvc>` の `ASvc`）のメソッドの呼び出しにする。型引数を書いた子クラスが無い型変数と、メソッドの型変数（`<T extends Svc> void f(T t)`）は、上限の型（`Svc`）の変数と同じにたどる
- フィールドの初期値と初期化ブロックの中の呼び出しもたどる。static でないものは `new` でそのクラスを作る呼び出しから呼ぶものとする。static のものは「クラスの名前（static の初期化）」という名前の、呼び出し元の無いメソッドにする。enum の定数の引数の中の呼び出し（`DO_NOTHING(I18nUtil.getString("..."))`）と、定数を作るときのコンストラクターの呼び出しも、この static の初期化から呼ぶものとする。ラムダかメソッド参照を入れたフィールド（`Runnable task = () -> ...;`）は「クラス.フィールド（フィールドのラムダ）」というメソッドにし、同じクラスかその外側のクラスでそのフィールドを書いたところ（`task.run()`、`executor.submit(task)`、`return task;`）から呼ぶものとする。そのフィールドを書いたところが同じファイルに無ければ、ほかのフィールドの初期値と同じく `new` から呼ぶものとする。呼び出し元の一覧ではフィールドの初期値の中の呼び出しを「クラス.フィールド」と表示する。レコードのコンパクトコンストラクターと、enum の定数ごとに書いたメソッドの中の呼び出しもたどる
- AOP の設定で差し替えた実装はたどらない。`@Profile` や `@Conditional` で切り替える Bean はどれも Bean として数える。型引数（`Repository<User>` と `Repository<Order>`）では Bean を区別しない

はじめて影響範囲を表示するときに、読み込んだフォルダの Java のソースをすべて解析します。Java のファイルが 3,600 個のプロジェクトで試したときは、5 秒ほどかかりました。調べる文はファイルの順に 500 件までです。さかのぼる深さは 15 段までで、1 つの文からたどるメソッドは 3,000 個までです。

### 条件を組み立てる

検索欄の左の「条件を組み立てる」を押すと、絞り込みの条件を選んで作るダイアログが開きます。条件を 1 行ずつ並べ、すべての条件に合う文を探します。検索欄にすでにテーブルや列の条件があれば、その条件を 1 行ずつ読み込んで開くので、そのまま直せます。

1. 条件の行で、列で絞り込むかテーブルで絞り込むかを選ぶ
2. テーブルと列を入れる。入力欄には読み込んだ文に出てくるテーブルと列が候補として出る。列を空欄にすると、そのテーブルのどれかの列を探す。読み込んだ文に出てこない名前を入れると、そのことを知らせる
3. 列なら、列を書いた句（WHERE、SELECT、SET など）を選ぶ。2 つ以上選ぶと、そのどれかに書いた文を探す。選ばなければ、どこに書いた列でも探す。テーブルなら、操作（SELECT・INSERT・UPDATE・DELETE）を選ぶ。SELECT には副問い合わせで読む文も、UPDATE には `ON DUPLICATE KEY UPDATE` や `ON CONFLICT ... DO UPDATE` を書いた INSERT も、DELETE には TRUNCATE も含む。MERGE は WHEN に書いた操作で数える
4. その条件に合う文を結果から除くときは、「合う文を除く」を選ぶ
5. 条件を増やすときは「＋ 条件を足す」を押す。行ごとに、その条件の説明と、その条件だけで当てはまる文の数が出る。ダイアログの下には、すべての条件に合う文の数が出る
6. 「この条件で検索」を押す。検索欄のテーブルと列の条件を、組み立てた条件に置き換えて探す。検索語と、`source:` のようなほかの条件は検索欄に残す

異なる条件のどれかに合う文（「users を更新する文」または「orders を読む文」）は探せません。1 つの条件の中では、テーブルや列の名前を `users|accounts` のように `|` で区切ると、どれかの名前に合う文を探せます。

### ファイルの一覧

左端に、読み込みで読んだファイル（XML、Java のソース、properties）をフォルダごとに一覧にします。SQL を書いたファイルは色の付いた印と太字の名前で表示します。SQL の無いファイル（mapper ではない Java のクラスや、`<sql>` だけの mapper XML など）は、枠だけの印と薄い色の名前で表示します。ファイルの一覧の上の「隠す」を押すと一覧を隠し、SQL の一覧の上の「ファイル一覧」を押すと、また表示します。

- SQL を書いたファイルとフォルダの右の数は、検索に一致した文の数。一致した文の無いファイルは薄く表示する。「SQL のあるファイルだけ」を選ぶと SQL の無いファイルを隠し、「一致のあるファイルだけ」を選ぶと一致した文の無いファイルを隠す
- SQL を書いたファイルを押すと、「SQL」のタブにファイルの全体を表示し、ファイルの中の検索に一致した最初の文を選ぶ。SQL の無いファイルを押すと、「ソース」のタブにファイルを表示する
- フォルダを押すたびに、開いた状態と閉じた状態が切り替わる。中のファイルが無く、フォルダが 1 つだけのフォルダは、`com/example` のように 1 行にまとめる
- SQL を書いたファイルとフォルダの行にマウスを乗せると、文の数の代わりに、じょうごの形の絞り込むボタンが出る。押すと、そのファイルか、そのフォルダの下のファイルの文だけを一覧に出す（`file:` の条件を検索欄に足す）
- 上の入力欄にファイル名の一部を入れると、名前で絞り込む。絞り込んでいるあいだは、フォルダをすべて開いて表示し、開け閉めはできない
- キーボードでは ↑ ↓ で行を移り、→ ← でフォルダを開け閉めし、Enter で押したときと同じようにファイルを表示する

### 詳細の表示と操作

右の欄の「SQL」のタブに、一覧で選んだ文の詳細を表示します。

- 構文解析: 解析できたか、文が使うテーブルと操作、参照する列と列を書いた句を表示する。テーブルや列を押すと、それを使う文に絞り込む。句の札（WHERE など）を押すと、その句にその列を書いた文に絞り込む。`<choose>` のある文は分岐ごとに SQL を作って解析する
- ${...} の値: SQL に残った `${...}` に、呼び出し元が渡す値を表示する（[`${...}` に入る値](#-に入る値)）
- 注意: Provider から推定した SQL であることや、`lang` 属性の指定などを表示する
- 展開した SQL / 元の XML（元の Java）: Provider の文では mapper のメソッドのあとに Provider のメソッドのソースを続けて、それぞれのファイルの行番号で表示する
- ファイル全体: 文を書いたファイルの全体を表示する。ファイルの中の文ごとに、先頭に種類と id を書いた行を入れ、押すとその文を選ぶ。選んでいる文の行には色を付ける。4 MB を超えるファイルは表示しない
- ファイルを開く: 文を書いたファイルを開く。既定では Windows でその拡張子に関連付けたアプリで開く。「設定」でエディタのコマンドを指定すると、そのエディタで文の開始行を開く
- エクスプローラー: ファイルのあるフォルダを開き、ファイルを選んだ状態にする
- SQL をコピー / ソースをコピー: 表示している SQL かソースをコピーする
- 条件をコメントで表示: 外すと、条件のコメントを除いた SQL を表示する
- 折り返す: 長い行を折り返して表示する。既定ではオン。外したときは横に動かして読む。横に動かしても行番号は見えたままになる

### ソースのタブ

呼び出し元か影響範囲のメソッドを押すと、右の欄の「ソース」のタブにそのファイルを色付けして表示し、その行に移ります。ファイルの一覧で SQL の無いファイルを押したときも、このタブに表示します。タブには表示しているファイルの名前を出します。このタブは一覧で選んだ文とは連動しないので、選んだ文とは別のファイルを表示していることがあります。Java のソースではキーワード、型、メソッドの宣言と呼び出し、定数、アノテーション、Javadoc のタグ、文字列の中のエスケープを色分けします。SQL を書いた文字列（大文字の SELECT や WHERE などを含む文字列）では、SQL の語と `#{...}`、`${...}` にも色を付けます。一覧で文を選ぶと「SQL」のタブ（「呼び出しの流れ」のタブを表示していれば、そのタブ）に切り替わり、「ソース」のタブを押すと、前に表示していたファイルの同じ場所に戻ります。

- 語を押すと、ファイルの中の同じ語に色を付け、下の欄にその語が出てくる行と定義の候補を並べる。行の一覧では、変数、引数、メソッドなどを宣言した行に「宣言」、値を代入した行に「代入」の印を付ける。行を押すと、その行に移る
- 定義の候補はメソッドの呼び出しなら呼び出し先のメソッド、クラスの名前ならそのクラスの宣言。インターフェースや親クラスの型の変数からの呼び出しでは、実装したクラスや子クラスのメソッドも並べる。呼び出し先が分からないときは、同じ名前のメソッドをすべて並べる。mapper のメソッドには、そのメソッドの文も並べ、文を押すと「SQL」のタブにその文を表示する
- Ctrl を押しながら語を押すか、語を押してから F12 を押すと、定義に移る。候補に mapper の文が 1 つだけあれば、その文を「SQL」のタブに表示する。メソッドやクラスの候補が無い変数は、その行から見える宣言のうち、いちばん内側のブロックのもの（フィールドより引数やローカル変数）に移る。候補が 2 つ以上あるときは移らないので、下の欄から選ぶ
- 「◀ 戻る」「進む ▶」で、前に表示した場所に戻る・進む
- 「エディタで開く」を押すと、「ファイルを開く」と同じ方法でそのファイルを開く。設定でエディタのコマンドを指定していれば、選んだ語の行か、移った先の行を開く

「宣言」と「代入」の印は行の文字の並びから決めます。型を調べないので、`order.status = 1` のように別のオブジェクトのフィールドに代入する行にも「代入」が付きます。定義の候補は影響範囲と同じ解析で探すので、はじめて探すときは Java のソースの解析に時間がかかります。

### キー操作

| キー | 操作 |
|---|---|
| `Ctrl+K` | 検索欄に移動する |
| `↑` `↓` | 一覧の選択を移動する（検索欄にいるときも使える） |
| `Enter` | 一覧で選んでいる文のファイルを開く |
| `F3` / `Shift+F3` | 次 / 前の一致に移動する |
| `Esc` | 検索欄を空にする。「ソース」のタブでは、語の色付けをやめる |
| `F12` | 「ソース」のタブで、選んだ語の定義に移る |
| `Alt+←` / `Alt+→` | 「ソース」のタブで、前に表示した場所に戻る / 進む |
| `Shift+F10` / アプリケーションキー | フォーカスのある所の、右クリックのメニューを出す。メニューの中は `↑` `↓` で移り、`Enter` で選び、`Esc` で閉じる |

### エディタの設定

「設定」でエディタのコマンドを指定します。`{file}` はファイルのパス、`{line}` は文の開始行に置き換わります。

| エディタ | コマンドの例 |
|---|---|
| VS Code | `code -g "{file}:{line}"` |
| Notepad++ | `notepad++.exe -n{line} "{file}"` |
| サクラエディタ | `sakura.exe -Y={line} "{file}"` |

コマンドが PATH に無いときは、実行ファイルを `"C:\Program Files\Notepad++\notepad++.exe"` のように絶対パスで書きます。

### `${...}` の値をたどる設定

「設定」の「SQL に残った `${...}` の値を、呼び出し元からたどる」で、`${...}` に入る値を調べるかどうかを選べます。既定では調べます。呼び出し元をさかのぼるための呼び出しの木は、すべての Java のソースを解析して作るので、大きなプロジェクトでは時間とメモリを使います。読み込みや画面が重いときは外してください。外すと、読み込みのときに値を調べず、呼び出しの木も作りません（影響範囲を表示したときは作ります）。呼び出しの木を作るまでは、詳細の呼び出し元にも呼び出しの木で見つけた呼び出しを足しません。変えた設定は次に読み込んだときから使います。

### 警告

読み込めなかったファイル、参照先が見つからない include、resultMap の `select` に書いた文が見つからないもの、重複した id（同じ databaseId のもの）、MyBatis で実行するとエラーになる書き方（`<script>` の中の `<include>`、MyBatis の知らない要素、DOCTYPE や namespace の無い mapper XML など）、意図した SQL にならない書き方（`<where>` の中で `1AND` のように語がつながるところ、取り除かれない `AND(` など）があると、右上に「警告」と件数が出ます。押すと一覧を確認できます。

このツールが読まないもので、調べ漏れにつながるものも警告に出します。

- Kotlin のソース（`.kt`）。その中に書いた mapper の SQL と mapper の呼び出しは、一覧、呼び出し元、影響範囲に出ない
- MyBatis-Plus、mybatis-plus-join、MyBatis-Flex、通用 Mapper（tk.mybatis）、MyBatis Mapper（io.mybatis）、MyBatis Dynamic SQL の型を継承した mapper。継承するだけでライブラリが作る文（MyBatis-Plus の `selectById` など）は、SQL がソースに無いので、一覧と CRUD 表に出ない
- MyBatis Generator の Example のクラス。Example で組み立てる条件（`andNameEqualTo` など）の列は、SQL に `${criterion.condition}` としか書かれないので、列の検索と列の使われ方の表に出ない
- MyBatis-Plus の `IService` と `ServiceImpl` を継承したクラス。継承したメソッド（`getById`、`list`、`save` など）はライブラリの中で mapper の文を呼ぶので、その呼び出しは呼び出し元、影響範囲、CRUD 表に出ない
- SQL の見つからない mapper の呼び出し（[呼び出し元](#呼び出し元)）。mapper ごとに、呼んでいるメソッドと呼んでいる所を書く。この呼び出しで使うテーブルは検索と CRUD 表に出ない
- 文の id の値が決まらない SqlSession の呼び出し（メソッドの戻り値や引数から組み立てた id と、条件演算子の片方の値）。その呼び出しは文の呼び出し元と影響範囲に入らない
- 型が決まらない式から、文の id と同じ名前のメソッドを呼んでいる所のうち、式に mapper か dao の語があるもの（`factory.getBean("userMapper").findAll()` など）。mapper の呼び出しなら、文の呼び出し元と影響範囲に入らない。Mockito の `verify(...)` と `when(...)` から呼ぶ所は、モックを確かめるだけで SQL を実行しないので数えない
- ストアドプロシージャと、FROM や JOIN に書いた関数の中で使うテーブルと列。テーブルと列の条件の検索、CRUD 表、列の使われ方の表に出ない（文の注意に、呼んでいる名前を表示する）

SQL の見つからない mapper の呼び出しがあると、CRUD 表、列の使われ方の表、影響範囲の上の件数の行に「SQL の見つからない mapper の呼び出しが 6 か所あります」のような注記と「警告を見る」のボタンを表示します。読めなかったファイル（解析できない mapper XML や Java のソースなど）があるとき、ライブラリの型を継承した mapper かサービスのクラスがあるとき（「MyBatis-Plus が作る文（SQL がソースに無い文）のテーブルは、ここに入っていません。」）、Kotlin のソースがあるとき、列の使われ方の表で Example のクラスがあるとき、ストアドプロシージャか関数を呼ぶ文があるときも、注記を表示します。ストアドプロシージャか関数を呼ぶ文は、CRUD 表と列の使われ方の表では、テーブルと列の条件を除けば検索に一致する文を数えます。SQL の一覧と影響範囲では、そのうちテーブルと列の条件で外れた文を数えます。SQL の一覧の上には「この一覧に入っていない文があります。」と表示し、押すと同じ注記を読めます。

MyBatis-Plus の型を継承した mapper とサービスのクラスでは、ライブラリが作る文が使うテーブルを、型引数のエンティティから MyBatis-Plus と同じ規則で推定します。エンティティの `@TableName` の名前か、無ければクラス名を小文字とアンダースコアにした名前（`UserInfo` なら `user_info`）を使い、`application.yml` などの `mybatis-plus.global-config.db-config.table-prefix` を前に付けます（`@TableName` に名前を書いたときは、`keepGlobalPrefix = true` のときだけ付ける）。schema（`@TableName` の `schema` か、`db-config` の `schema`）があれば、`app.users` のように前に付けます。Wrapper の `inSql` や `apply`、`exists` などに書いた SQL の `from` と `join` の後ろのテーブルも、MyBatis-Plus の文が使うテーブルとします。どの Wrapper をどの mapper に渡すかは調べないので、すべての MyBatis-Plus の文がこれらのテーブルを使うものとします。テーブルを指定した検索（`table:users`、`update:users`、`where:users.email` など）では、これらのテーブルと一致するものだけを注記に数えます。テーブルを指定しない検索と、テーブルを推定できない次のものは、いつも数えます。

- エンティティのソースが無いもの
- `db-config` の `table-format` を設定したとき
- `application.yml` と `application-prod.yml` のように、設定ファイルによって `db-config` の値が違うとき。1 つの `application.yml` の中で、`---` で区切ったプロファイルごとに値が違うときと、`db-config: { table-prefix: t_ }` のように 1 行に書いたときも、値が分からないので推定しない
- `bootstrap.yml` や `spring.config.import` で、Nacos などの設定サーバーから設定を読むとき
- Java のコード（`setTablePrefix` など）か Spring の XML でテーブル名の作り方を設定したときと、動的なテーブル名（`DynamicTableNameInnerInterceptor`）を使うとき
- Wrapper に変数の SQL を渡したときと、`"select id from " + table` のようにテーブル名を足して SQL を組み立てたとき
- mapper に書いたメソッド（XML も注釈も無いメソッド）と、`BaseMapper` に無いメソッドの呼び出し
- MyBatis-Plus 以外のライブラリ（mybatis-plus-join の `selectJoinList` など）の文と、SqlSession に渡した文字列の id

推定したテーブルは警告の一覧に「UserMapper: users」の形で出すので、実際のテーブルと違うときは、そこで分かります。推定できないときは、その理由と見つけた場所を警告に書きます。

## コマンドラインで使う

```powershell
.\cli.bat C:\work\app --word update:users
```

一致した文と、そのテーブル、展開した SQL を表示します。オプションの一覧は `cli.bat` を引数なしで実行すると表示されます。Java を探す順は `start.bat` と同じです。コマンドラインも画面の既定と同じく `${...}` に入る値を呼び出し元から読むので、`table:sales` で `FROM ${table}` の文も探せます。

## 制限

- 実行時のパラメータは分からないので、表示と検索に使う SQL は、動的 SQL のすべての分岐をつなげて展開する。そのため、`<choose>` を含む文などはそのままでは実行できない SQL になる。構文解析では `<choose>` の分岐ごとに SQL を作る（6 通りまで）。`<choose>` を使わずに、同時には真にならない `<if>` を並べた文（`test="sort == 'asc'"` と `test="sort == 'desc'"`、`test="x != null"` と `test="x == null"` など）も、`<if>` を 1 つずつ選んで構文解析する。同時には真にならないと見分けるのは、test が `==`、`!=`、`.equals(...)`、`!` で `null` や文字列と比べる形か、それらを `and` でつないだ形のときだけ
- `<foreach>` は 1 回分だけ展開する
- `#{...}` と、値の分からない `${...}` は、そのまま残す。構文解析では `${...}` をテーブル名や列名の位置の値として扱う。MyBatis Generator の `${criterion.condition} #{criterion.value}` のように、`${...}` のすぐあとに値を書いたところは、`${...}` に列と演算子（`name =` など）が入るものとして読む。この `${...}` は列の使われ方の表に `users.${criterion.condition}` のような列として出る
- `${...}` に入る値として表示するのは、見つけた呼び出し元が渡す値だけ。リフレクションのように、呼び出し元として見つけられない呼び出しの値は含まない。さかのぼって見つけた値には、インターフェースの実装が複数あるときのように、実際にはこの文まで届かない値が混じることがある
- テーブルの検索と CRUD 表で `${...}` の代わりに使うのは、mapper を呼ぶ行で値が決まるもの（文字列や定数）だけ。呼び出し元の引数をそのまま渡す呼び出しで、さかのぼって見つけた値は使わない。共通の DAO を通して SqlSession に渡す値も読まない
- Provider の SQL はソースから推定したもの。実行時の条件で句が変わる SQL や、変数に入れたオブジェクトのメソッドで組み立てる SQL は、実際と違うことがある
- テーブルと列は、構文解析の結果から取り出す。構文解析できない SQL は FROM / JOIN / INTO / UPDATE / DROP TABLE / TRUNCATE の直後の名前からテーブルを推定し、一覧に「推定」と表示する。コメント（`--` と `/* */`）と文字列（`'...'`）の中の語は使わない。列と句は取り出さない。SQL が空の文には「推定」を表示しない。推定した操作は名前の直前の語で決める。`INTO` の直後は行を作る（`MERGE INTO` の直後は行を作り、更新もする）、`UPDATE` の直後は更新する、`DELETE FROM`、`DROP TABLE`、`TRUNCATE` の直後は削除するテーブルにし、ほかは読むテーブルにする（Oracle の `INSERT ALL INTO a ... INTO b ...` は a も b も行を作るテーブルになる）。`WITH d AS (...)` で付けた名前はテーブルにしない。直前の語から書き込み先が 1 つも決まらないときは、最初のテーブルを文の種類（`<insert>` や `<update>`）の操作にする
- SQL Server の角かっこの名前（`[dbo].[Users]`）は、PostgreSQL の配列の添え字（`tags[1]`）と区別するため、ふつうに構文解析できなかったときだけ名前として読み直す。SQL Server の `OUTPUT inserted.id` と MySQL の `LOCK IN SHARE MODE` は、構文解析できなかったときに取り除いて読み直す。これらの句に書いた列は数えない
- テーブルを付けずに書いた列は、その列を書いた SELECT（副問い合わせ）の FROM と JOIN に書いたものがテーブル 1 つだけのとき、そのテーブルの列とする。2 つ以上書いたときは「?.列」になり、`where:users.email` のようにテーブルを付けた条件には一致しない（`where:email` なら一致する）。UPDATE の SET の左辺は、FROM にほかのテーブルを書いても、更新するテーブルの列とする（MySQL の `UPDATE a JOIN b SET ...` は、b の列も更新できるので除く）
- FROM の副問い合わせと WITH の名前の列（`(SELECT uid FROM orders) o` の `o.uid`）は、中の SELECT で同じ名前の項目をたどり、元のテーブルの列（`orders.uid`）として数える。`SUM(x) AS s` のような計算した値の項目は列に数えない。中の SELECT が `SELECT *` なら中のテーブルの列とし、中にテーブルを 2 つ以上書いたときは「?.列」になる
- 副問い合わせの中の列は副問い合わせの中の句と、副問い合わせを書いた外側の句の両方に数える。`WHERE id IN (SELECT user_id FROM orders)` の `orders.user_id` は SELECT と WHERE になる
- Kotlin のソースと、jar の中の mapper は読まない。MyBatis-Plus の `BaseMapper` の `selectById` のように、ライブラリが起動時に作る文も、ソースに SQL が無いので一覧に出ない。Kotlin のソースと、ライブラリの型を継承した mapper とサービスのクラスは警告に出し、ライブラリが作る文を呼んでいる所は「SQL の見つからない mapper の呼び出し」の警告に出す。jar の中にしかない mapper では、その型の変数からの呼び出しを見つけられず、SqlSession に文字列で渡した id だけを警告に出す
- MyBatis Dynamic SQL の `SqlProviderAdapter` を使う文（MyBatis Generator の MyBatis3DynamicSql で作る `selectMany` など）は、呼び出し元が Java で組み立てた SQL を実行するので、SQL とテーブルを表示しない。「注意」にその旨を表示する
- 継承元のインターフェースに書いたアノテーションの文は、MyBatis では継承した mapper ごとに `UserMapper.selectAll` のような id で登録されるが、ここでは継承元の namespace の文として 1 つだけ表示する。継承した mapper の型や文字列の id からの呼び出しは、この文の呼び出し元にまとめる
- iBATIS 2 の SQL マップ（`<sqlMap>` の XML）は読まない。見つけたときは警告に出す
- mapper XML は XML の宣言の `encoding` の文字コードで読む。`Shift_JIS` と宣言したファイルは、Windows で書いた機種依存文字（`①`、`㈱` など）も読めるように Windows-31J として読む。Java のソースは UTF-8 として読み、読めなければ Windows-31J として読む
- Java のソースは、Java 21 までの書き方（パターンの switch、レコードのパターンなど）と、Java 22 の名前の無い変数（`catch (Exception _)`）を読む。解析できないファイルは警告に出し、そのファイルの中の呼び出しは数えない
- `target`、`build`、`bin`、`out` のフォルダは読まない（ビルドの出力にある mapper のコピーを、二重に読まないため）。ただし、`src` の下にあるもの（`src/main/java/com/example/batch/out` のようなパッケージのフォルダ）は読む。`.git` などのフォルダは読まない。権限が無いなどで開けないフォルダがあれば、警告する
- 一覧に表示するのは並べ替えた順で先頭の 1,000 件まで。それより多いときは、検索語を足して絞り込むか、CSV に出力する

## 安全のための作り

画面とアプリの間の通信には、PC の中だけで使う HTTP サーバーを使います。

- `127.0.0.1` だけで待ち受けるので、ほかの PC からは接続できない
- 起動するたびに合言葉を作り、アプリが開いた画面にだけ埋め込む。ブラウザで開いたほかのサイトは合言葉を読み取れないので、ファイルを開くなどの操作を呼び出せない
- 待ち受けるポートは 18765。ほかのアプリが使っていれば、空いているポートを使う
- 画面に中身を表示するのは、読み込みで読んだファイル（XML、Java のソース、properties）だけ。パスを指定して、ほかのファイルを読み出すことはできない

設定（最近読み込んだフォルダ、エディタのコマンド）はレジストリの `HKEY_CURRENT_USER\Software\JavaSoft\Prefs\mybatissqlsearch` に、ログは `%LOCALAPPDATA%\MyBatisSqlSearch\app.log` に保存します。

## ビルド

Maven と JDK 17 以降が必要です。`build.bat` は `start.bat` と同じく、`JAVA_HOME`、PATH の順に JDK を探し、バージョンが 17 以降の最初の JDK でビルドします。

```powershell
.\build.bat
```

`target\dist` に、実行可能 jar（`mybatis-sql-search.jar`）と `start.bat`、`cli.bat`、`stop.bat` ができます。アプリを起動したままだと jar を上書きできないので、`build.bat` は起動しているアプリを終了させてからビルドします。配布するときは `target\dist` フォルダをまとめてコピーします。

テストだけを実行するときは `mvn test` を実行します。テストでは、同じ mapper を実際の MyBatis（テストのときだけ使う依存）でも組み立てて、展開した SQL を比べます。

## ソースの構成

| パッケージ・フォルダ | 役割 |
|---|---|
| `mybatissqlsearch.xml` | XML を行番号付きで読む |
| `mybatissqlsearch.core` | ファイルを探し、mapper XML の文を SQL に展開する |
| `mybatissqlsearch.javasrc` | Java のソースから、アノテーションと Provider の文を読む。文の呼び出し元を探し、`${...}` に入る値を呼び出し元から読む |
| `mybatissqlsearch.sql` | 展開した SQL を構文解析して、テーブルと列、列を書いた句を取り出す |
| `mybatissqlsearch.search` | 検索と絞り込みの条件、一致した範囲の計算 |
| `mybatissqlsearch.web` | HTTP サーバー、起動と終了、タスクトレイ |
| `src/main/resources/web` | 画面の HTML、CSS、JavaScript |
| `src/dist` | 配布する `start.bat`、`cli.bat`、`stop.bat` |

SQL の構文解析には [JSqlParser](https://github.com/JSQLParser/JSqlParser)、Java のソースの解析には [JavaParser](https://javaparser.org/) を使います。

改修するときのルールは [CONTRIBUTING.md](CONTRIBUTING.md) にあります。
