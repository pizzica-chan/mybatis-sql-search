# MyBatis SQL Search

フォルダの下にある MyBatis の mapper XML と、mapper インターフェースの Java のソースを読み込み、各文（select / insert / update / delete）を SQL に展開して、SQL の内容で検索する Windows 向けのアプリです。展開した SQL を構文解析して、文が使うテーブルと、テーブルに対する操作（作る・読む・更新する・削除する）も表示します。画面はブラウザに表示します。

## できること

- フォルダの下の mapper XML（ルート要素が `<mapper>` のファイル）と、MyBatis のアノテーションで SQL を書いた Java のソースを読み込む
- 動的 SQL のすべての分岐を残して SQL に展開し、`/*IF name != null*/ ... /*END IF*/` のように条件をコメントで残した形と、コメントを除いた形で表示する
- 展開した SQL を構文解析し、文が使うテーブルと操作（C / R / U / D）、参照する列と、列を書いた句（WHERE や JOIN など）を取り出す
- テーブルごとに、そのテーブルを作る・読む・更新する・削除する文の数を表にする（CRUD 表）
- 列ごとに、その列を WHERE・JOIN・SELECT などのどこで使う文が何件あるかを表にする
- `update:users` や `cond:users.email` のような条件で、構文解析の結果から文を絞り込む。条件は画面で選んで作ることもできる
- 元の XML や Java の記述を、ファイルの行番号付きで表示する。文のあるファイルを左端に一覧にし、ファイルの全体も表示する
- 文を呼び出している Java のコードを探し、呼び出しの見つからない文を絞り込む。呼び出し元を API やスケジュールなどの入口までさかのぼり、影響範囲を表示する
- 検索結果、CRUD 表、列の使われ方の表を CSV に出力する（Excel で開ける UTF-8）

## 対応する MyBatis の書き方

### mapper XML

| 書き方 | 扱い |
|---|---|
| `<include>` | 参照先の `<sql>` に置き換える。別の mapper の `<sql>`、入れ子の include、`<property>` による `${...}` の置き換えにも対応する。`${...}` は MyBatis と同じく、参照先の中の要素の属性（`<trim prefix="${kw}">` や `<foreach open="${open}">` など）でも置き換える。入れ子の include の refid も MyBatis と同じく文のある mapper の namespace で探す。参照元の `<sql>` の namespace でしか見つからないときは、SQL を表示したうえで警告する（MyBatis では実行するとエラーになる） |
| `<if>`、`<choose>` / `<when>` / `<otherwise>` | すべての分岐を残す。`<choose>` の外に書いた `<when>` と `<otherwise>` は mapper XML では警告する（MyBatis は mapper XML を DTD で検証するので、実行するとエラーになる）。`<script>` の中では MyBatis と同じく、`<when>` を `<if>` と同じに扱う |
| `<where>`、`<set>`、`<trim>` | `<where>` は先頭の `AND` / `OR` を、`<set>` は先頭と末尾の `,` を、`<trim>` は `prefixOverrides` と `suffixOverrides` に書いたものを、MyBatis と同じ規則で取り除く。`AND(` のように後ろに空白の無い `AND` は MyBatis でも取り除かれないので、警告する。MyBatis はこの中の部品（テキストや `<if>` の中身）を空白を入れずにつなげるので、`<if test="a">x = 1</if><if test="b">AND y = 2</if>` は `x = 1AND y = 2` になる。このように語がつながるところは、MyBatis と同じに展開して警告する |
| `<foreach>` | 中身を 1 回分だけ展開し、`open` と `close` を付ける |
| `<bind>`、`<selectKey>` | 条件のコメントとして表示する |
| `<![CDATA[ ]]>`、`&lt;` などの文字参照 | 元の文字に戻す |
| `databaseId` | 同じ id の文を databaseId ごとに別の文として読む。include の参照先も、MyBatis と同じく、文と同じ databaseId の `<sql>`、databaseId の無い `<sql>` の順に選ぶ |
| `lang` 属性、`statementType="CALLABLE"` | 文の注意として表示する |
| 上のどれでもない要素（`<b>` など） | 要素の中の文字だけを SQL に使い、警告する（MyBatis では実行するとエラーになる） |

### `${...}` の値

MyBatis と同じく、次の値で `${...}` を置き換えます。値の分からない `${...}` はそのまま残します。

- mybatis-config.xml の `<properties>`。子の `<property>` を読んだあと、`resource` か `url` で指定したファイルを読む。実行時のクラスパスは分からないので、ファイルは読み込むフォルダの中から、パスの末尾が一致するものを探す
- Spring Boot の application.properties の `mybatis.configuration-properties.*`
- include の `<property>`
- `org.apache.ibatis.parsing.PropertyParser.enable-default-value` が `true` のときは、`${名前:既定値}` の既定値

### Java のアノテーション

`org.apache.ibatis.annotations` を import している Java のソースを読みます。namespace はインターフェースの完全な名前、id はメソッド名になります。

| 書き方 | 扱い |
|---|---|
| `@Select` / `@Insert` / `@Update` / `@Delete` | 値の配列は MyBatis と同じく空白でつなぐ。文字列の連結、テキストブロック、同じクラスやほかのクラスの定数、static import した定数の値を使う |
| `<script>` で始まる値 | mapper XML と同じ動的 SQL として展開する。`<include>` は MyBatis では使えない（実行するとエラーになる）ので、参照先を展開して表示したうえで警告する |
| `databaseId`、`@Select.List` など | databaseId ごとに別の文として読む |
| `@SelectKey` | 条件のコメントとして表示する |
| `@SelectProvider` などの Provider | Provider クラスのメソッドのソースから SQL を推定する（次の節） |

### Provider の SQL の推定

Provider のメソッドは実行しないで、ソースを読んで SQL を組み立てます。メソッドは MyBatis と同じく、`method` で指定した名前、指定が無ければ `provideSql`（Provider が `ProviderMethodResolver` を実装していれば mapper のメソッドと同じ名前）で、Provider の親クラスから受け継いだメソッドも含めて探します。`method` を指定せず `provideSql` も無いときは、mapper のメソッドと同じ名前のメソッドがあれば、そのメソッドから推定した SQL を表示し、MyBatis では実行するとエラーになることを「注意」に表示します。

- SQL ビルダー（`new SQL() {{ SELECT(...); FROM(...); }}` や `new SQL().SELECT(...).FROM(...)`）は、呼び出しを書いた順に集めて、MyBatis と同じ形の SQL にする
- 副問い合わせを別の `new SQL()` で組み立てて引数に渡した SQL も、MyBatis と同じ形にする（変数に入れてから渡したものを含む）。SQL ビルダーを引数に渡した同じクラスのメソッド（`addConditions(sql, p)` のような、共通の条件を足すメソッド）の中の呼び出しも、呼んだ位置に入れる
- 文字列の組み立ては、`+` による連結、`+=`、`StringBuilder#append`、`StringJoiner#add`、`String.join`（`List.of` や `Arrays.asList` で並べた値を含む）、`String.format`、同じクラスのメソッドの戻り値を追う。同じクラスのメソッドに渡した値（`build("users")` の `"users"`）は、そのメソッドの引数の値として使う
- `if` の中で足す句もすべて含める
- 三項演算子（`条件 ? a : b`）は、条件が成り立つ側（`a`）の値を使う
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

## 使い方

1. 上の欄に、mapper XML や mapper の Java のソースがあるフォルダのパスを入れて「読み込み」を押す。「参照…」を押すと、フォルダを選ぶダイアログが開く。エクスプローラーの「パスのコピー」で付く前後の `"` は、付けたままでよい
2. 検索欄に語を入力すると、入力に合わせて一覧が絞り込まれる。一覧には文の id と mapper のクラス名、SQL の中で一致した箇所の前後、文が使うテーブルと操作を表示する。一致する文が無いときは、文の種類の絞り込みや「単語単位」のように、変えると見つかるかもしれない指定と、それを変えて探すボタンを表示する
3. 一覧で文を選ぶと、右に展開した SQL を表示し、一致した箇所に色を付ける。右上の ▲ ▼ で一致した箇所を順に移動できる

画面のボタンやチェックボックスにマウスを乗せてしばらく待つと、その説明を表示します。タッチ操作では表示しません。

### 検索の書き方

| 入力の例 | 探す文 |
|---|---|
| `users email` | `users` と `email` の両方を含む文 |
| `"order by u.id"` | 空白を含む語句 `order by u.id` を含む文 |
| `users -delete` | `users` を含み、`delete` を含まない文 |
| `a.id=b.id` | `a.id=b.id` を含む文。`a.id = b.id` のように記号の前後に空白がある文も見つかる |

SQL の中の改行や連続する空白は 1 つの空白として扱うので、改行をまたぐ語句も見つかります。検索の対象は条件のコメントを除いた SQL です。

### 絞り込みの条件

「名前:値」の形の語で、構文解析の結果から文を絞り込みます。検索語と組み合わせられ、先頭に `-` を付けると条件に合わない文を探します。値の中の `*` と `?` はワイルドカードで、`|` は「または」の区切りです。正規表現の検索では入力の全体を正規表現として扱うので、この条件は使えません。

条件を 2 つ以上書くと、すべての条件に合う文だけを残します。「すべての語」と「いずれかの語」の切り替えで変わるのは、検索語の組み合わせ方だけです。

| 入力の例 | 探す文 |
|---|---|
| `table:users` | テーブル `users` を使う文。`sales.users` のようにスキーマを付けた名前も含む |
| `select:users`、`insert:users`、`update:users`、`delete:users` | `users` を読む・行を作る・更新する・削除する文。副問い合わせで読む文も `select:` に含む |
| `col:email`、`col:users.email` | 列 `email` を参照する文。`col:users.*` は `users` のどれかの列を参照する文 |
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

### 検索欄の下の項目

- すべての語 / いずれかの語 / 正規表現: 正規表現は Java の書き方で書く
- 大文字・小文字を区別: 既定では区別しない
- 単語単位: `users` で探したとき、`app_users` や `user_roles` には一致させない
- ID・ファイル名も検索: SQL に加えて、`namespace.id` とファイルのパスも検索の対象にする
- SELECT / INSERT / UPDATE / DELETE: クリックで種類ごとに含めるかを切り替える。Ctrl を押しながらクリックすると、その種類だけにする。数字は種類で絞り込む前の一致件数を表す

検索の条件は URL の `#` 以降に入るので、ブラウザのブックマークに登録しておくと、同じ条件ですぐに検索できます。

### テーブル（CRUD）の表

一覧の上の「テーブル（CRUD）」を押すと、検索に一致した文が使うテーブルの表に切り替わります。C / R / U / D の列はそのテーブルを作る・読む・更新する・削除する文の数です。数を押すと `update:users` のような条件を検索欄に足して、その文の一覧に戻ります。列の見出しを押すと並び順が変わります。

### 列の使われ方の表

一覧の上の「列の使われ方」を押すと、検索に一致した文が使う列の表に切り替わります。SELECT・JOIN・WHERE などの列の数字は、その句にその列を書いた文の数です。数を押すと `where:users.email` のような条件を検索欄に足して、その文の一覧に戻ります。

- 表の上の欄にテーブルの名前を入れると、そのテーブルの列だけを表示する
- 「?.列」は、FROM と JOIN にテーブルなどを 2 つ以上書いた SELECT で、テーブルを付けずに書いた列（どのテーブルの列かが決まらない）
- 見出しの GROUP は GROUP BY、ORDER は ORDER BY のこと

たとえば、検索欄を空にしてテーブルの欄に `users` を入れると、`users` のどの列が、いくつの文の WHERE や JOIN に出てくるかが分かります。

### CSV に出力

「CSV に出力」は表示している一覧に合わせて出力します。文の一覧では検索に一致した文を、一覧の並び順で出力します。CRUD 表と列の使われ方の表では、表の上の欄での絞り込みと、見出しで選んだ並び順のまま、表の行をすべて出力します。影響範囲では入口から文までの呼び出しの経路ごとに 1 行を出力します。

`=`、`+`、`-`、`@` で始まる値は Excel で開いたときに数式として扱われないように、先頭に `'` を付けます。

### 呼び出し元

文の詳細に、その文を呼び出している Java のコード（ファイル、行、メソッド）を表示します。呼び出し元を押すと、「ファイルを開く」と同じ方法でそのファイルを開きます。設定でエディタのコマンドを指定していれば、その行を開きます。検索欄に `called:no` と書くと、呼び出しの見つからない文に絞り込めます。

見つけるのは、次の 2 つの書き方です。

- mapper インターフェースの型の変数、フィールド、引数からのメソッド呼び出しとメソッド参照（`userMapper.findById(id)`、`session.getMapper(UserMapper.class).findById(id)`、`ids.stream().map(userMapper::findById)`）。同じクラスのメソッドが返す mapper からの呼び出し（`getUserMapper().findById(id)`）も含む
- SqlSession のメソッドに文の id を文字列で渡す呼び出し（`session.selectList("com.example.UserMapper.findAll")`）

型を厳密には調べず、変数を宣言した型の名前と import から mapper を決めます。`var` で宣言した変数の型は、`getMapper(UserMapper.class)` や Spring の `getBean(UserMapper.class)` の引数から決めます。型を書かないラムダの引数は、`mappers.forEach(m -> m.findById(1))` の `List<UserMapper> mappers` のように、変数の型引数の型にします。mapper と同じ名前のほかのクラス（MapStruct の `UserMapper` など）を import しているファイルの呼び出しは数えません。mapper インターフェースを継承したインターフェース（`interface UserMapper extends BaseMapper<User>`）からの呼び出しは、MyBatis と同じく継承元の文を呼ぶものとして数えます。親クラスで宣言したフィールドは親クラスの宣言から型を決めます。親クラスが読み込んだフォルダの外にあるときは、`userMapper` のような名前から `UserMapper` と推定します。リフレクションや、id を組み立てて渡す呼び出しは見つけられないので、`called:no` の文が使われていないとは限りません。

resultMap に書いたネストした select（`<association select="...">`、`<collection select="...">`、`<discriminator>` の `<case select="...">`、`<constructor>` の `<arg select="...">`、Java の `@One(select = ...)`、`@Many(select = ...)`、`@Arg(select = ...)`）で実行する文には、その resultMap を使う文の呼び出し元も表示します。`extends` で継承した resultMap と、`<association resultMap="...">` や Java の `@Many(resultMap = ...)` のように入れ子にした resultMap の中の select も読みます。resultMap を使う文とは、`resultMap` 属性か Java の `@ResultMap` でその resultMap を指定した文のことです（Java の `@Results(id = "...")` で名前を付けた resultMap を含む）。この呼び出し元には、コードが呼ぶ文を「UserMapper.findUserWithRoles（resultMap）」のような印で添えます。`called:no` の絞り込みでも、この呼び出し元を数えます。

### 影響範囲

一覧の上の「影響範囲」を押すと、検索に一致した文を呼び出している Java のメソッドから、呼び出し元を入口までさかのぼった結果を表示します。テーブルや列を変えるときに、影響する API や処理を調べるのに使います。たとえば検索欄に `update:users` と書くと、`users` を更新する文から、その文を使う API までの経路が分かります。

- 入口は API（`@GetMapping` などを付けたメソッド。クラスの `@RequestMapping` のパスとつないで表示する）、定期実行（`@Scheduled`）、イベント（`@EventListener`、`@KafkaListener` など）、`main`、テスト（`@Test` など）。テストは「テストも入口にする」を選んだときだけ表示する
- 入口を開くと、入口から文までの呼び出しの経路を表示する。経路は文ごとにいちばん短いものを 1 つ表示する。メソッドを押すとそのファイルを開き、文を押すとその文を右に表示する
- 「呼び出し元が見つからないメソッド」には、さかのぼった先で呼び出し元が見つからないメソッドを表示する。JSP やほかのモジュールから呼ぶメソッド、リフレクションで呼ぶメソッドなどがここに入る
- 「文から呼び出し元へ」では文から 1 段ずつ呼び出し元を開いてたどれる
- 「Markdown をコピー」を押すと、入口と経路を Markdown でコピーする。Issue やレビューのコメントに貼れる

呼び出し先は「呼び出し元」と同じく、型を厳密には調べず、変数を宣言した型の名前と import から決めます。そのうえで、次のようにたどります。

- インターフェースや親クラスの型の変数からの呼び出しを、実装したクラスや子クラスのメソッドの呼び出しにも数える（`UserService` の変数から `UserServiceImpl` のメソッドへ）。子クラスが親クラスから受け継いだメソッドも数える（`class ItemService extends AbstractCrudService implements CrudService` なら、`CrudService` の変数から `AbstractCrudService` のメソッドへ）。Java と同じく、親クラスのメソッドはインターフェースの default メソッドより先に動き、default メソッドが複数あるときは、ほかの候補のインターフェースを継承した、より具体的なインターフェースのものが動くものとする
- 親クラスで宣言したフィールドの型と、親クラスのメソッドもたどる
- Spring が Bean を入れるフィールドからの呼び出しは、Spring と同じ順に Bean を選び、その Bean のクラスで動くメソッドだけを呼ぶものとして数える。Bean を入れるフィールドとして見るのは、`@Autowired`、`@Inject`、`@Resource` を付けたフィールドと、Bean のクラスの、static でなく初期値を書いていないフィールド（コンストラクターで受け取るフィールドなど）。コンストラクターの引数を `this.target = mailNotifier;` のように別の名前のフィールドに入れるときは、引数に付けた `@Qualifier` と引数の名前を、そのフィールドの Bean を選ぶのに使う。`@Autowired` などを付けた setter で受け取るフィールドも同じに扱う。Bean ではないクラスのフィールドには、Bean ではない実装も入りうるので、すべての実装を数える
- Bean を選ぶ順は `@Qualifier`、`@Named`、`@Resource` に書いた名前、型の Bean が 1 つだけのときのその Bean、`@Primary` の Bean、フィールドの名前と同じ名前の Bean。名前を書かない `@Resource` はフィールドの名前と同じ名前の Bean を選び、その名前の Bean が無ければ型で選ぶ。Bean として見るのは、次のクラス。型の Bean が 1 つも見つからないときは、すべての実装を数える
  - `@Service` や `@Component` などを付けたクラスと、それらを付けたアノテーション（`@Service` を付けた `@UseCase` など）を付けたクラス
  - `@Bean` のメソッドが返すクラス（戻り値の型と、`return` で返す `new` のクラス）。`@Bean` のメソッドに付けた `@Primary` と `@Qualifier` も読む
  - Spring の XML の設定ファイル（ルート要素が `<beans>` のファイル）の `<bean class="...">` で登録したクラス。`<property name="printer" ref="inkPrinter"/>` で入れる Bean は、そのプロパティの setter が値を入れるフィールドの `@Qualifier` と同じに扱う
- `NotifyService s = new SmsNotifyService()` のように、`new` で作ったクラスが分かる変数からの呼び出しは、宣言の型ではなくそのクラスのメソッドの呼び出しにする。ただし、あとで別のものを代入する変数は宣言の型にする。フィールドで `new` のクラスを使うのは、final か、private でクラスの中で代入しないフィールドだけ
- `new` で作った Runnable、Callable、Thread、TimerTask のクラスは、作った場所から `run()` や `call()` を呼ぶものとする（`executor.execute(new ExportTask())` など）。Spring の `TransactionCallback` と `TransactionCallbackWithoutResult` のクラスも、作った場所から `doInTransaction(...)` や `doInTransactionWithoutResult(...)` を呼ぶものとする
- メソッドの戻り値からの呼び出し（`getService().find()`、`UserDao.getInstance().find()`、`dao().repo().load()`）は、呼んだメソッドを宣言した戻り値の型で呼び出し先を決める。戻り値の型がフォルダの外の型や型引数（`T`）のときはたどらない
- resultMap のネストした select で実行する文は、その resultMap を使う文と同じ経路でたどり、経路に「UserMapper.findUserWithRoles（resultMap）」のような印を付ける。Markdown と CSV の経路では文の手前に「→ コードが呼ぶ文の id（resultMap）」を書く
- `publishEvent(new OrderCreated())` のように発行したイベントは、そのクラスか親クラスを受け取るメソッド（`@EventListener`、`@TransactionalEventListener`、`ApplicationListener` の `onApplicationEvent`）を、発行した場所から呼ぶものとする。イベントを受け取るメソッドは入口としても表示する。イベントのクラスがフォルダの中に無いときと、変数の型からイベントのクラスが分からないときは、受け取るメソッドを呼ぶものとはしない
- インターフェースや親クラスの型からの呼び出しのうち、実際に動くメソッドの候補が 2 個以上あるものには「実装 2 個」のような印を付ける。印の付いた呼び出しは、そのメソッドを呼ぶとは限らない。Markdown と CSV の経路には「→（実装 2 個）」と書く
- ラムダや無名クラスの中の呼び出しは、それを書いたメソッドからの呼び出しにする。型を書かないラムダの引数は、`notifiers.forEach(n -> n.send())` の `List<NotifyService> notifiers` のように、変数の型引数から型を決める（`stream()` や `filter(...)` をつないだ式と、Map の `forEach((k, v) -> ...)`、`values()`、`keySet()` を含む）。型が分からない引数からの呼び出しはたどらない
- `new` で書いたコンストラクターの呼び出しと、`this(...)`、`super(...)` もたどる。`super.find()` は親クラスのメソッドだけを呼ぶものとして数える
- インターフェースのメソッドに付けたマッピング（OpenAPI Generator で作るインターフェースなど）は、実装したメソッドの入口にする。`@FeignClient` を付けたインターフェースのマッピングは入口にしない
- API のパスの先頭にはメソッドを動かすコントローラーの `@RequestMapping` のパスを付ける。共通のコントローラーの抽象クラスに書いたマッピングは、それを継承したコントローラーごとのパスを並べる（`GET /items/{id}, /orders/{id}`）
- 呼び出し先のメソッドは名前と引数の数で決める。引数の数が同じオーバーロードは区別しない
- フィールドの初期値や初期化ブロックの中の呼び出し、AOP の設定で差し替えた実装、親クラスの型引数で型が決まるフィールド（`class BaseService<M> { protected M mapper; }`）からの呼び出しはたどらない。`@Profile` や `@Conditional` で切り替える Bean はどれも Bean として数える。型引数（`Repository<User>` と `Repository<Order>`）では Bean を区別しない

はじめて影響範囲を表示するときに、読み込んだフォルダの Java のソースをすべて解析します。Java のファイルが 3,600 個のプロジェクトで試したときは、5 秒ほどかかりました。調べる文はファイルの順に 500 件までです。さかのぼる深さは 15 段までで、1 つの文からたどるメソッドは 3,000 個までです。

### 条件を組み立てる

検索欄の下の「条件を組み立てる」を押すと、絞り込みの条件を選んで作るダイアログが開きます。

1. 探すもの（列かテーブル）を選ぶ
2. テーブルと列を入れる。入力欄には読み込んだ文に出てくるテーブルと列が候補として出る。列を空欄にすると、そのテーブルのどれかの列を探す。読み込んだ文に出てこない名前を入れると、そのことを知らせる
3. 列なら、列をどこで使っているか（WHERE、SELECT、SET など）を選ぶ。2 つ以上選ぶと、そのどれかで使っている文を探す。選ばなければ、どこで使っていても探す。テーブルなら、操作（読む・行を作る・更新する・削除する）を選ぶ
4. ダイアログの下のほうに、探す文の説明と、当てはまる文の数が出る。検索欄に検索語や条件が入っていれば、それと合わせたときの数も出る
5. 「この条件で絞り込む」を押す。条件を検索欄に足して、検索欄にすでにある条件や検索語と組み合わせて探す

### ファイルの一覧

左端に、文のあるファイルをフォルダごとに一覧にします。文の無いファイル（`<sql>` だけの mapper XML など）は出ません。文の一覧の上の「ファイル」を押すと、表示と非表示を切り替えます。

- ファイル名とフォルダ名の右の数は、検索に一致した文の数。一致した文の無いファイルは薄く表示する。「一致のあるファイルだけ」を選ぶと、一致した文の無いファイルを隠す
- ファイルを押すと、右にファイルの全体を表示し、ファイルの中の検索に一致した最初の文を選ぶ
- フォルダを押すたびに、開いた状態と閉じた状態が切り替わる。中のファイルが無く、フォルダが 1 つだけのフォルダは、`com/example` のように 1 行にまとめる
- 行にマウスを乗せると出る「絞り込む」を押すと、そのファイルか、そのフォルダの下のファイルの文だけを一覧に出す（`file:` の条件を検索欄に足す）
- 上の入力欄にファイル名の一部を入れると、名前で絞り込む。絞り込んでいるあいだは、フォルダをすべて開いて表示し、開け閉めはできない
- キーボードでは ↑ ↓ で行を移り、→ ← でフォルダを開け閉めし、Enter でファイルの全体を表示する

### 詳細の表示と操作

- 構文解析: 解析できたか、文が使うテーブルと操作、参照する列と列を書いた句を表示する。テーブルや列を押すと、それを使う文に絞り込む。`<choose>` のある文は分岐ごとに SQL を作って解析する
- 注意: Provider から推定した SQL であることや、`lang` 属性の指定などを表示する
- 展開した SQL / 元の XML（元の Java）: Provider の文では mapper のメソッドのあとに Provider のメソッドのソースを続けて、それぞれのファイルの行番号で表示する
- ファイル全体: 文を書いたファイルの全体を表示する。ファイルの中の文ごとに、先頭に種類と id を書いた行を入れ、押すとその文を選ぶ。選んでいる文の行には色を付ける。4 MB を超えるファイルは表示しない
- ファイルを開く: 文を書いたファイルを開く。既定では Windows でその拡張子に関連付けたアプリで開く。「設定」でエディタのコマンドを指定すると、そのエディタで文の開始行を開く
- エクスプローラー: ファイルのあるフォルダを開き、ファイルを選んだ状態にする
- SQL をコピー / ソースをコピー: 表示している SQL かソースをコピーする
- 条件をコメントで表示: 外すと、条件のコメントを除いた SQL を表示する
- 折り返す: 長い行を折り返して表示する。既定ではオン。外したときは横に動かして読む。横に動かしても行番号は見えたままになる

### キー操作

| キー | 操作 |
|---|---|
| `Ctrl+K` | 検索欄に移動する |
| `↑` `↓` | 一覧の選択を移動する（検索欄にいるときも使える） |
| `Enter` | 一覧で選んでいる文のファイルを開く |
| `F3` / `Shift+F3` | 次 / 前の一致に移動する |
| `Esc` | 検索欄を空にする |

### エディタの設定

「設定」でエディタのコマンドを指定します。`{file}` はファイルのパス、`{line}` は文の開始行に置き換わります。

| エディタ | コマンドの例 |
|---|---|
| VS Code | `code -g "{file}:{line}"` |
| Notepad++ | `notepad++.exe -n{line} "{file}"` |
| サクラエディタ | `sakura.exe -Y={line} "{file}"` |

コマンドが PATH に無いときは、実行ファイルを `"C:\Program Files\Notepad++\notepad++.exe"` のように絶対パスで書きます。

### 警告

読み込めなかったファイル、参照先が見つからない include、resultMap の `select` に書いた文が見つからないもの、重複した id（同じ databaseId のもの）、MyBatis で実行するとエラーになる書き方（`<script>` の中の `<include>`、MyBatis の知らない要素、DOCTYPE や namespace の無い mapper XML など）、意図した SQL にならない書き方（`<where>` の中で `1AND` のように語がつながるところ、取り除かれない `AND(` など）があると、右上に「警告」と件数が出ます。押すと一覧を確認できます。

## コマンドラインで使う

```powershell
.\cli.bat C:\work\app --word update:users
```

一致した文と、そのテーブル、展開した SQL を表示します。オプションの一覧は `cli.bat` を引数なしで実行すると表示されます。Java を探す順は `start.bat` と同じです。

## 制限

- 実行時のパラメータは分からないので、表示と検索に使う SQL は、動的 SQL のすべての分岐をつなげて展開する。そのため、`<choose>` を含む文などはそのままでは実行できない SQL になる。構文解析では `<choose>` の分岐ごとに SQL を作る（6 通りまで）。`<choose>` を使わずに、同時には真にならない `<if>` を並べた文（`test="sort == 'asc'"` と `test="sort == 'desc'"`、`test="x != null"` と `test="x == null"` など）も、`<if>` を 1 つずつ選んで構文解析する。同時には真にならないと見分けるのは、test が `==`、`!=`、`.equals(...)`、`!` で `null` や文字列と比べる形か、それらを `and` でつないだ形のときだけ
- `<foreach>` は 1 回分だけ展開する
- `#{...}` と、値の分からない `${...}` は、そのまま残す。構文解析では `${...}` をテーブル名や列名の位置の値として扱う
- Provider の SQL はソースから推定したもの。実行時の条件で句が変わる SQL や、ほかのクラスのメソッドで組み立てる SQL は、実際と違うことがある
- テーブルと列は、構文解析の結果から取り出す。構文解析できない SQL は FROM / JOIN / INTO / UPDATE の直後の名前からテーブルを推定し、一覧に「推定」と表示する。列と句は取り出さない。SQL が空の文には「推定」を表示しない
- テーブルを付けずに書いた列は、その列を書いた SELECT（副問い合わせ）の FROM と JOIN に書いたものがテーブル 1 つだけのとき、そのテーブルの列とする。2 つ以上書いたときは「?.列」になり、`where:users.email` のようにテーブルを付けた条件には一致しない（`where:email` なら一致する）
- 副問い合わせの中の列は副問い合わせの中の句と、副問い合わせを書いた外側の句の両方に数える。`WHERE id IN (SELECT user_id FROM orders)` の `orders.user_id` は SELECT と WHERE になる
- application.yml、Kotlin のソース、jar の中の mapper は読まない
- `target`、`build`、`bin`、`out` と、`.git` などのフォルダは読まない（ビルドの出力にある mapper のコピーを、二重に読まないため）
- 一覧に表示するのは並べ替えた順で先頭の 1,000 件まで。それより多いときは、検索語を足して絞り込むか、CSV に出力する

## 安全のための作り

画面とアプリの間の通信には、PC の中だけで使う HTTP サーバーを使います。

- `127.0.0.1` だけで待ち受けるので、ほかの PC からは接続できない
- 起動するたびに合言葉を作り、アプリが開いた画面にだけ埋め込む。ブラウザで開いたほかのサイトは合言葉を読み取れないので、ファイルを開くなどの操作を呼び出せない
- 待ち受けるポートは 18765。ほかのアプリが使っていれば、空いているポートを使う
- 画面に中身を表示するのは、読み込んだ文のあるファイルだけ。パスを指定して、ほかのファイルを読み出すことはできない

設定（最近読み込んだフォルダ、エディタのコマンド）はレジストリの `HKEY_CURRENT_USER\Software\JavaSoft\Prefs\mybatissqlsearch` に、ログは `%LOCALAPPDATA%\MyBatisSqlSearch\app.log` に保存します。

## ビルド

Maven と JDK 17 以降が必要です。`build.bat` は `start.bat` と同じく、`JAVA_HOME`、PATH の順に JDK を探し、バージョンが 17 以降の最初の JDK でビルドします。

```powershell
.\build.bat
```

`target\dist` に、実行可能 jar（`mybatis-sql-search.jar`）と `start.bat`、`cli.bat` ができます。配布するときは `target\dist` フォルダをまとめてコピーします。

テストだけを実行するときは `mvn test` を実行します。テストでは、同じ mapper を実際の MyBatis（テストのときだけ使う依存）でも組み立てて、展開した SQL を比べます。

## ソースの構成

| パッケージ・フォルダ | 役割 |
|---|---|
| `mybatissqlsearch.xml` | XML を行番号付きで読む |
| `mybatissqlsearch.core` | ファイルを探し、mapper XML の文を SQL に展開する |
| `mybatissqlsearch.javasrc` | Java のソースから、アノテーションと Provider の文を読む。文の呼び出し元を探す |
| `mybatissqlsearch.sql` | 展開した SQL を構文解析して、テーブルと列、列を書いた句を取り出す |
| `mybatissqlsearch.search` | 検索と絞り込みの条件、一致した範囲の計算 |
| `mybatissqlsearch.web` | HTTP サーバー、起動と終了、タスクトレイ |
| `src/main/resources/web` | 画面の HTML、CSS、JavaScript |
| `src/dist` | 配布する `start.bat` と `cli.bat` |

SQL の構文解析には [JSqlParser](https://github.com/JSQLParser/JSqlParser)、Java のソースの解析には [JavaParser](https://javaparser.org/) を使います。
