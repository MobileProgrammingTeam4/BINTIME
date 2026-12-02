package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class KookminDepartmentsTest {

    @Test
    public void emptyQuery_returnsAll() {
        assertEquals(KookminDepartments.all().size(), KookminDepartments.search(null).size());
        assertEquals(KookminDepartments.all().size(), KookminDepartments.search("  ").size());
        // 단과대학 15곳의 학부·학과 59개 (docs/KMU-ONLY.md 4장)
        assertEquals(59, KookminDepartments.all().size());
    }

    @Test
    public void list_isKookminOfficialUnits() {
        Set<String> names = new HashSet<>();
        for (KookminDepartments.Department d : KookminDepartments.all()) {
            assertTrue("중복 학과: " + d.name, names.add(d.name));
            // 프로필 저장 규칙(학과 1~50자)을 지킨다
            assertNull(d.name, ProfileValidator.validateDepartment(d.name));
            assertTrue(d.name, d.name.length() <= 50);
            assertFalse(d.college.isEmpty());
        }
        assertTrue(names.contains("소프트웨어학부"));
        assertTrue(names.contains("인공지능학부"));
        // 예전 시연용 목록의 국민대에 없는 학과는 없다
        assertFalse(names.contains("컴퓨터공학과"));
        assertFalse(names.contains("소프트웨어학과"));
        // 교양대학·교직과정부·센터는 학과가 아니라 뺀다
        assertTrue(KookminDepartments.search("교양대학").isEmpty());
        assertTrue(KookminDepartments.search("교직과정부").isEmpty());
        assertTrue(KookminDepartments.search("센터").isEmpty());
    }

    @Test
    public void search_matchesNameCollegeOrMajor() {
        List<KookminDepartments.Department> byName = KookminDepartments.search("소프트웨어");
        assertTrue(byName.stream().anyMatch(d -> d.name.equals("소프트웨어학부")));

        List<KookminDepartments.Department> byCollege = KookminDepartments.search("조형대학");
        assertEquals(9, byCollege.size());
        assertTrue(byCollege.stream().allMatch(d -> d.college.equals("조형대학")));

        // 전공 이름으로도 찾는다: 피아노전공 → 음악학부
        List<KookminDepartments.Department> byMajor = KookminDepartments.search("피아노");
        assertEquals(1, byMajor.size());
        assertEquals("음악학부", byMajor.get(0).name);

        // 영문은 대소문자 무시
        assertEquals("International Business", KookminDepartments.search("international").get(0).name);
    }

    @Test
    public void subtitle_showsCollegeAndMajors() {
        KookminDepartments.Department software = KookminDepartments.search("소프트웨어학부").get(0);
        assertEquals("소프트웨어융합대학 · 소프트웨어전공", software.subtitle());
        KookminDepartments.Department economics = KookminDepartments.search("경제학과").get(0);
        assertEquals("경상대학", economics.subtitle());
    }

    @Test
    public void search_noMatch_returnsEmpty() {
        assertTrue(KookminDepartments.search("없는학과xyz").isEmpty());
    }
}
