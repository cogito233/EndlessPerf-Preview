// "Shop" order-processing scenario: customers, items, orders, order_lines.
// Data is generated server-side with deterministic formulas (INSERT ... SELECT FROM SYSTEM_RANGE),
// in the order a typical application does it: DDL (tables + indexes) first, then bulk load.
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

public class OrdersScenario implements Bench.Scenario {
    int customers, items, orders;
    int[] weights;
    AtomicLong nextOrder;
    static final String[] STATUS = {"NEW", "PAID", "SHIPPED", "CLOSED"};

    public void init(Map<String, String> a) {
        customers = Integer.parseInt(a.getOrDefault("customers", "20000"));
        items = Integer.parseInt(a.getOrDefault("items", "10000"));
        orders = Integer.parseInt(a.getOrDefault("orders", "400000"));
        // open_orders, new_order, pay_order, customer_report, item_history
        String[] w = a.getOrDefault("mix", "35,20,15,15,15").split(",");
        weights = Arrays.stream(w).mapToInt(Integer::parseInt).toArray();
        nextOrder = new AtomicLong(orders + 1L);
    }

    public void load(Connection c) throws SQLException {
        Bench.exec(c,
            "CREATE TABLE customers(id INT PRIMARY KEY, name VARCHAR(40) NOT NULL, region INT NOT NULL, tier INT NOT NULL)",
            "CREATE INDEX idx_customers_region ON customers(region)",
            "CREATE TABLE items(id INT PRIMARY KEY, category INT NOT NULL, name VARCHAR(40) NOT NULL, price DECIMAL(10,2) NOT NULL, stock INT NOT NULL)",
            "CREATE INDEX idx_items_category ON items(category)",
            "CREATE TABLE orders(id BIGINT PRIMARY KEY, customer_id INT NOT NULL, status VARCHAR(10) NOT NULL, created_day INT NOT NULL, total DECIMAL(12,2) NOT NULL)",
            "CREATE INDEX idx_orders_status ON orders(status)",
            "CREATE INDEX idx_orders_day ON orders(created_day)",
            "CREATE INDEX idx_orders_customer ON orders(customer_id)",
            "CREATE TABLE order_lines(order_id BIGINT NOT NULL, line_no INT NOT NULL, item_id INT NOT NULL, qty INT NOT NULL, PRIMARY KEY(order_id, line_no))",
            "CREATE INDEX idx_lines_item ON order_lines(item_id)");
        Bench.exec(c,
            "INSERT INTO customers SELECT X, 'customer-'||X, MOD(X*7,20), MOD(X,3) FROM SYSTEM_RANGE(1," + customers + ")",
            "INSERT INTO items SELECT X, MOD(X,50), 'item-'||X, MOD(X*17,1000)+1, 1000000 FROM SYSTEM_RANGE(1," + items + ")",
            "INSERT INTO orders SELECT X, 1+MOD(X*7919," + customers + "), CASE WHEN MOD(X*37+11,100)<3 THEN 'NEW' WHEN MOD(X*37+11,100)<8 THEN 'PAID' WHEN MOD(X*37+11,100)<20 THEN 'SHIPPED' ELSE 'CLOSED' END, MOD(X*13,365), MOD(X*101,50000)/100.0 FROM SYSTEM_RANGE(1," + orders + ")",
            "INSERT INTO order_lines SELECT (X-1)/4+1, MOD(X-1,4)+1, 1+MOD(X*104729," + items + "), 1+MOD(X,5) FROM SYSTEM_RANGE(1," + (4L * orders) + ") WHERE MOD(X-1,4) < 1+MOD((X-1)/4+1,4)");
    }

    public void verify(Connection c, StringBuilder out) throws SQLException {
        // Deterministic sample of the same queries the transactions run, before any mutation.
        try (PreparedStatement p1 = c.prepareStatement("SELECT id, total FROM orders WHERE customer_id=? AND status=? ORDER BY id");
             PreparedStatement p2 = c.prepareStatement("SELECT status, COUNT(*), SUM(total) FROM orders WHERE customer_id=? AND created_day BETWEEN ? AND ? GROUP BY status ORDER BY status");
             PreparedStatement p3 = c.prepareStatement("SELECT COUNT(*), SUM(l.qty) FROM orders o JOIN order_lines l ON l.order_id=o.id WHERE o.customer_id=? AND l.item_id BETWEEN ? AND ?");
             PreparedStatement p4 = c.prepareStatement("SELECT c.region, COUNT(*), SUM(o.total) FROM customers c JOIN orders o ON o.customer_id=c.id WHERE c.region=? AND o.status='PAID' GROUP BY c.region")) {
            SplittableRandom r = new SplittableRandom(7);
            for (int i = 0; i < 40; i++) {
                int cu = 1 + r.nextInt(customers);
                p1.setInt(1, cu); p1.setString(2, STATUS[i % 4]); out.append("q1 ").append(cu).append('\n'); Bench.dump(p1.executeQuery(), out);
                int d = r.nextInt(300);
                p2.setInt(1, cu); p2.setInt(2, d); p2.setInt(3, d + 60); out.append("q2\n"); Bench.dump(p2.executeQuery(), out);
                int it = 1 + r.nextInt(items - 500);
                p3.setInt(1, cu); p3.setInt(2, it); p3.setInt(3, it + 500); out.append("q3\n"); Bench.dump(p3.executeQuery(), out);
            }
            for (int reg = 0; reg < 3; reg++) { p4.setInt(1, reg); out.append("q4\n"); Bench.dump(p4.executeQuery(), out); }
        }
    }

    public String[] txNames() { return new String[]{"open_orders", "new_order", "pay_order", "customer_report", "item_history"}; }
    public int[] txWeights() { return weights; }

    public void tx(int type, Connection c, SplittableRandom r) throws SQLException {
        int cu = 1 + r.nextInt(customers);
        switch (type) {
            case 0: { // a customer's orders in a given state (UI: "my open orders")
                try (PreparedStatement p = c.prepareStatement("SELECT id, total, created_day FROM orders WHERE customer_id=? AND status=? ORDER BY id")) {
                    p.setInt(1, cu); p.setString(2, r.nextInt(4) == 0 ? "PAID" : "NEW");
                    try (ResultSet rs = p.executeQuery()) { while (rs.next()) rs.getLong(1); }
                }
                break;
            }
            case 1: { // place an order with 1..4 lines and decrement stock
                long id = nextOrder.getAndIncrement();
                int n = 1 + r.nextInt(4);
                int[] its = new int[n];
                for (int i = 0; i < n; i++) its[i] = 1 + r.nextInt(items);
                Arrays.sort(its);
                try (PreparedStatement po = c.prepareStatement("INSERT INTO orders VALUES (?,?,'NEW',?,?)");
                     PreparedStatement pl = c.prepareStatement("INSERT INTO order_lines VALUES (?,?,?,?)");
                     PreparedStatement ps = c.prepareStatement("UPDATE items SET stock = stock - ? WHERE id = ?")) {
                    po.setLong(1, id); po.setInt(2, cu); po.setInt(3, 365 + r.nextInt(30)); po.setBigDecimal(4, new java.math.BigDecimal(r.nextInt(50000)).movePointLeft(2));
                    po.executeUpdate();
                    for (int i = 0; i < n; i++) {
                        int q = 1 + r.nextInt(5);
                        pl.setLong(1, id); pl.setInt(2, i + 1); pl.setInt(3, its[i]); pl.setInt(4, q); pl.executeUpdate();
                        ps.setInt(1, q); ps.setInt(2, its[i]); ps.executeUpdate();
                    }
                }
                break;
            }
            case 2: { // pay the customer's oldest NEW order
                try (PreparedStatement p = c.prepareStatement("SELECT MIN(id) FROM orders WHERE customer_id=? AND status='NEW'");
                     PreparedStatement u = c.prepareStatement("UPDATE orders SET status='PAID' WHERE id=? AND status='NEW'")) {
                    p.setInt(1, cu);
                    long id = 0;
                    try (ResultSet rs = p.executeQuery()) { if (rs.next()) id = rs.getLong(1); }
                    if (id != 0) { u.setLong(1, id); u.executeUpdate(); }
                }
                break;
            }
            case 3: { // customer statement for a date window
                try (PreparedStatement p = c.prepareStatement("SELECT status, COUNT(*), SUM(total) FROM orders WHERE customer_id=? AND created_day BETWEEN ? AND ? GROUP BY status")) {
                    int d = r.nextInt(330);
                    p.setInt(1, cu); p.setInt(2, d); p.setInt(3, d + 30);
                    try (ResultSet rs = p.executeQuery()) { while (rs.next()) rs.getLong(2); }
                }
                break;
            }
            default: { // did this customer buy items in a catalog range?
                try (PreparedStatement p = c.prepareStatement("SELECT COUNT(*), SUM(l.qty) FROM orders o JOIN order_lines l ON l.order_id=o.id WHERE o.customer_id=? AND l.item_id BETWEEN ? AND ?")) {
                    int it = 1 + r.nextInt(items - 200);
                    p.setInt(1, cu); p.setInt(2, it); p.setInt(3, it + 200);
                    try (ResultSet rs = p.executeQuery()) { while (rs.next()) rs.getLong(1); }
                }
            }
        }
    }

    public String invariants(Connection c, long[] committed) throws SQLException {
        try (Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM orders WHERE id > " + orders);
            rs.next(); long newOrders = rs.getLong(1);
            if (newOrders != committed[1]) return "new orders in db " + newOrders + " != committed " + committed[1];
            rs = s.executeQuery("SELECT (SELECT SUM(CAST(stock AS BIGINT)) FROM items) + (SELECT COALESCE(SUM(qty),0) FROM order_lines WHERE order_id > " + orders + ")");
            rs.next(); long st = rs.getLong(1);
            if (st != 1000000L * items) return "stock not conserved: " + st;
            rs = s.executeQuery("SELECT COUNT(*) FROM orders o WHERE NOT EXISTS (SELECT 1 FROM order_lines l WHERE l.order_id=o.id)");
            rs.next(); if (rs.getLong(1) != 0) return "orders without lines: " + rs.getLong(1);
        }
        return null;
    }
}
