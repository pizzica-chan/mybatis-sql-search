package p.mapper;
public interface BaseMapper<T> {
    T selectById(long id);
}
