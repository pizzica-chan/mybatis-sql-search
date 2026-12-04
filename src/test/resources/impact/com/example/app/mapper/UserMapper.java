package com.example.app.mapper;

import java.util.Map;

public interface UserMapper {

    Map<String, Object> findById(long id);

    int updateEmail(long id, String email);

    java.util.List<Map<String, Object>> findOrders(long userId);

    int countUsers();

    int insertMail();

    int insertSms();

    int insertAudit();

    Map<String, Object> findUserWithRoles(long id);

    java.util.List<Map<String, Object>> findRoles(long userId);

    java.util.List<Map<String, Object>> exportUsers();

    int deleteAll();
}
