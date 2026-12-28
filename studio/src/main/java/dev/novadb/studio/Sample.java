package dev.novadb.studio;

import dev.novadb.Database;
import dev.novadb.sql.SqlEngine;
import java.io.IOException;

final class Sample {
    static final String QUERY = """
            SELECT id, name, department, city, salary
            FROM employees
            WHERE salary >= 5000
            ORDER BY salary DESC
            LIMIT 50;""";

    private Sample() {}

    static void populate(Database db) throws IOException {
        var sql = new SqlEngine(db);
        sql.execute("CREATE TABLE employees (id INT, name TEXT, department TEXT, city TEXT, salary INT)");
        sql.execute("CREATE TABLE departments (id INT, name TEXT)");
        sql.execute("CREATE TABLE offices (id INT, city TEXT)");
        sql.execute("CREATE TABLE projects (id INT, name TEXT)");
        String[] names = {"Leila Mansour", "Noah Patel", "Maya Chen", "Samir Ali", "Elena Ruiz",
                "Alex Morgan", "Hana Kim", "Omar Aziz", "Amelia Reed", "Joe Ellis", "Eva Lane",
                "Tariq Saleh", "Lin Zhu", "Asha Shah", "Leo Rossi", "Sofia Costa", "Jin Lee", "Adam Park"};
        String[] teams = {"Engineering", "Design", "Operations", "Product", "Finance"};
        String[] cities = {"Amman", "London", "Toronto", "Dubai"};
        for (int i = 0; i < teams.length; i++) db.insert("departments", i + 1, teams[i]);
        for (int i = 0; i < cities.length; i++) db.insert("offices", i + 1, cities[i]);
        for (int i = 0; i < names.length; i++) {
            db.insert("employees", 1001 + (i * 7) % 19, names[i], teams[i % teams.length],
                    cities[i % cities.length], 9800 - 250 * i);
        }
        db.insert("projects", 1, "Mobile app");
        db.insert("projects", 2, "Customer research");
    }
}
