package e.s;

import retrofit2.http.GET;

/** Retrofit のクライアント。API を呼ぶ側なので入口にしない */
public interface Client {
    @GET("users")
    String list();
}
