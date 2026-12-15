package com.ypemc.mapferry.hook;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;

/** Complete weekly schedules consumed by Maps 26.49's opening-hours model (ooi.o). */
final class NativeDetailHours {
    private static final String DAYS = "日一二三四五六"; // Maps wire values, Sunday first
    private static final int WEEK = 0x7f;
    private static final String DAY = "周[一二三四五六日天]";
    private static final String RANGE = "(?:至|到|[-~～–])";
    private static final Pattern PREFIX = Pattern.compile("^(每天|每日|周末|" + DAY
            + "(?:" + RANGE + "周?[一二三四五六日天]|(?:[、,，]周?[一二三四五六日天])+)?)[：:]?");
    private static final Pattern TIME = Pattern.compile("([0-9]{1,2}):([0-9]{2})" + RANGE
            + "(次日)?([0-9]{1,2}):([0-9]{2})");
    private static final Pattern ALWAYS = Pattern.compile("24小时(?:营业|开放)?|全天(?:营业|开放)?");
    private static final Pattern CLOSED = Pattern.compile("休息|闭馆|闭店|不营业|不开放");

    private NativeDetailHours() {}

    static void append(Wire row, String hours) {
        if (hours == null || hours.isEmpty() || hours.length() > 1024) return;
        String text = hours.trim().replaceAll("[\\s\\u3000]+", "").replace("星期", "周");
        boolean yearRound = text.startsWith("全年");
        if (yearRound) text = text.substring(2).replaceFirst("^[：:]", "");
        Wire week = new Wire();
        int covered = 0, closed = 0, spill = 0;
        // Match complete clauses only. Never turn an unreported weekday or a seasonal exception
        // into the host's implicit "closed" status. Commas also separate split shifts within a day.
        String[] clauses = text.split("[;；]|(?<=[0-9馆息业放店])[,，]?(?=周)", -1);
        for (String clause : clauses) {
            Matcher prefix = PREFIX.matcher(clause);
            int days;
            if (prefix.find()) {
                days = days(prefix.group(1));
                clause = clause.substring(prefix.end());
            } else if (clauses.length == 1 && (yearRound || ALWAYS.matcher(clause).matches())) {
                days = WEEK;
            } else {
                return;
            }
            if (days == 0 || (covered & days) != 0) return;
            covered |= days;
            if (CLOSED.matcher(clause).matches()) {
                closed |= days;
                continue;
            }
            if (ALWAYS.matcher(clause).matches()) {
                add(week, days, 0, 1440);
                continue;
            }
            for (String shift : clause.split("[、,，]", -1)) {
                Matcher times = TIME.matcher(shift);
                if (!times.matches()) return;
                int start = minutes(times.group(1), times.group(2));
                int end = minutes(times.group(4), times.group(5));
                if (start < 0 || start >= 1440 || end < 0 || start == end) return;
                if (times.group(3) != null && end >= start) return;
                if (end < start && end != 0) spill |= ((days << 1) & WEEK) | (days >>> 6);
                add(week, days, start, end);
            }
        }
        if (covered != WEEK || week.size() == 0 || (spill & closed) != 0) return;
        Wire business = new Wire();
        business.message(9, week); // cqyd.j
        row.message(6, business);
        row.text(41, "Asia/Shanghai"); // cqyu.ac, the place's local time zone
    }

    private static int days(String spec) {
        if (spec.equals("每天") || spec.equals("每日")) return WEEK;
        if (spec.equals("周末")) return 0x41;
        String weekdays = spec.replace("周", "").replace('天', '日');
        int first = DAYS.indexOf(weekdays.charAt(0));
        if (weekdays.length() == 1) return 1 << first;
        int result = 0;
        if (weekdays.matches(".*[、,，].*")) {
            for (String day : weekdays.split("[、,，]")) result |= 1 << DAYS.indexOf(day);
        } else {
            int last = DAYS.indexOf(weekdays.charAt(weekdays.length() - 1));
            for (int d = first; ; d = (d + 1) % 7) {
                result |= 1 << d;
                if (d == last) break;
            }
        }
        return result;
    }

    private static int minutes(String hour, String minute) {
        int h = Integer.parseInt(hour);
        int m = Integer.parseInt(minute);
        return h > 24 || m >= 60 || (h == 24 && m != 0) ? -1 : 60 * h + m;
    }

    private static void add(Wire week, int days, int start, int end) {
        Wire clock = range(time(start), time(end));
        if (days == WEEK) {
            Wire component = new Wire();
            component.message(1, clock);
            week.message(1, component);
            return;
        }
        for (int day = 0; day < 7; day++) {
            if ((days & (1 << day)) == 0) continue;
            Wire weekday = new Wire();
            weekday.integer(4, day);
            weekday.integer(5, 0); // cczm: weekday selector (Sunday=0)
            Wire component = new Wire();
            component.message(1, range(weekday, weekday));
            component.message(1, clock);
            week.message(1, component);
        }
    }

    private static Wire range(Wire start, Wire end) {
        Wire range = new Wire();
        range.integer(1, 2); // cczn: bounded interval
        range.message(6, start);
        range.message(7, end);
        return range;
    }

    private static Wire time(int minutes) {
        Wire point = new Wire(); // cczm.d: minute, cczm.e: hour
        point.integer(2, minutes % 60);
        point.integer(3, (minutes / 60) % 24);
        return point;
    }
}
