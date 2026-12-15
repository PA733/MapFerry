package com.ypemc.mapferry.hook;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Decode fixed supplier schedules using Maps' own timezone, weekday and interval model. */
final class NativeResponseArtHours {
    static void verify(ClassLoader host) throws Exception {
        String[] weekdays = {"09:00-12:00", "13:00-17:45"};
        Object split = schedule(host, "周一至周五 09:00-12:00,13:00-17:45；周末 10:15-18:30");
        day(host, split, "MONDAY", weekdays);
        day(host, split, "FRIDAY", weekdays);
        day(host, split, "SATURDAY", "10:15-18:30");
        day(host, split, "SUNDAY", "10:15-18:30");

        Object closed = schedule(host, "周一闭馆；周二至周日 09:30-18:00");
        day(host, closed, "MONDAY");
        day(host, closed, "SUNDAY", "09:30-18:00");

        Object night = schedule(host, "每天 21:00-次日02:00");
        day(host, night, "SATURDAY", "21:00-02:00+");
        day(host, night, "SUNDAY", "21:00-02:00+");
        day(host, schedule(host, "周一至周日 00:00-24:00"), "SUNDAY", "00:00-00:00+");
        day(host, schedule(host, "24小时营业"), "MONDAY", "00:00-00:00+");
        day(host, schedule(host, "每日 20:00-24:00"), "FRIDAY", "20:00-00:00+");

        for (String incomplete : new String[]{"今天 09:00-12:00", "周末10:00-18:00", "每天 09:00-18:00节假日除外",
                "周一至周日 24:00-25:00", "周一至周日 09:00-08:60", "周一至周日 09:00-09:00",
                "周一至周六21:00-02:00；周日闭馆", "每日10:00-18:00；周日闭馆"}) {
            NativePlaceResponse.Wire row = new NativePlaceResponse.Wire();
            NativeDetailHours.append(row, incomplete);
            if (row.size() != 0) throw new AssertionError("Unexpected hours for " + incomplete);
        }
    }

    private static Object schedule(ClassLoader host, String text) throws Exception {
        NativePlaceResponse.Wire row = new NativePlaceResponse.Wire();
        NativeDetailHours.append(row, text);
        Class<?> proto = host.loadClass("cnrh"), rowType = host.loadClass("cqyu");
        Object decoded = proto.getMethod("parseFrom", proto, byte[].class).invoke(null,
                rowType.getField("a").get(null), row.toByteArray());
        Class<?> placeBuilder = host.loadClass("ool");
        Object builder = placeBuilder.getConstructor().newInstance();
        placeBuilder.getMethod("N", rowType).invoke(builder, decoded);
        Object model = placeBuilder.getMethod("a").invoke(builder);
        Class<?> place = host.loadClass("ooi");
        if (!"Asia/Shanghai".equals(place.getMethod("bz").invoke(model))) throw new AssertionError("Timezone differs");
        return place.getMethod("o").invoke(model);
    }

    private static void day(ClassLoader host, Object schedule, String weekday, String... expected) throws Exception {
        Class<?> dayType = host.loadClass("j$.time.DayOfWeek"), intervalType = host.loadClass("bakv");
        Object day = schedule.getClass().getMethod("b", dayType).invoke(schedule, dayType.getField(weekday).get(null));
        Field list = day.getClass().getDeclaredField("c");
        list.setAccessible(true);
        List<String> actual = new ArrayList<>();
        for (Object interval : (List<?>) list.get(day)) {
            Object from = intervalType.getField("b").get(interval);
            if (!((Enum<?>) from).name().equals(weekday)) continue; // an overnight shift from yesterday
            boolean overnight = from != intervalType.getField("c").get(interval);
            actual.add(intervalType.getField("e").get(interval) + "-" + intervalType.getField("f").get(interval)
                    + (overnight ? "+" : ""));
        }
        Collections.sort(actual);
        if (!actual.equals(Arrays.asList(expected))) throw new AssertionError(weekday + " schedule " + actual
                + " differs from " + Arrays.toString(expected));
    }
}
