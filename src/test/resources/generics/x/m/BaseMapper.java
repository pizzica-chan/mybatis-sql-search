package x.m;
public interface BaseMapper<T> {
    T findById(long id);
    long count();
    default T mustFind(long id) { return findById(id); }
}
