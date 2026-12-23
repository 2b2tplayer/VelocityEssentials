package com.bladehonor.ve.util;

import com.mysql.cj.jdbc.MysqlDataSource;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * MySQL 连接工厂。
 *
 * <p>直接由本插件内置的驱动创建连接，<b>不走</b> {@link java.sql.DriverManager}：
 * 代理里其它插件也可能打包了 MySQL 驱动并注册到全局 DriverManager，
 * 一旦由对方的驱动建立连接，就会出现两个插件类加载器混用同一套驱动类，
 * 触发 {@code IllegalAccessError: failed to access class com.mysql.cj...}。
 */
public final class MySql {

    private MySql() {
    }

    public static Connection open(String url, String user, String password) throws SQLException {
        MysqlDataSource source = new MysqlDataSource();
        source.setURL(url);
        source.setUser(user);
        source.setPassword(password);
        return source.getConnection();
    }
}
