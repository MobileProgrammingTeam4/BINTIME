package com.team4.bintime.profile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 프로필 등록·수정의 학과 검색 목록 (Figma 116:2685 학과 검색). 국민대학교 학부 단과대학별 학부·학과.
 * BIN TIME 은 국민대 학생만 이용한다(2026-12-02 SM 결정). 프로필에는 학부·학과 이름(name)을 저장한다.
 *
 * 출처: 국민대학교 공식 홈페이지 「대학조직」 https://www.kookmin.ac.kr/user/unIntr/unSttu/univOrgn/index.do
 * 확인 날짜: 2026-12-02. 이름은 페이지 표기를 그대로 쓴다(「자동차모빌리티대학【전공자율선택】」만 괄호를 빼서 적었다). 교양대학·교직과정부(학과가 아님)와
 * 센터·시설(공학교육혁신센터, 학술림관리소, 공연장, 전공상담센터)은 뺐다.
 * 학과가 바뀌면 위 페이지를 다시 확인해 이 목록과 확인 날짜를 고친다. 기존 계정의 학과 값은 Rules 가
 * 목록을 검사하지 않으므로 그대로 저장·표시된다(데이터 이전 없음).
 */
public final class KookminDepartments {

    public static final String SOURCE_URL = "https://www.kookmin.ac.kr/user/unIntr/unSttu/univOrgn/index.do";
    public static final String VERIFIED_AT = "2026-12-02";

    public static final class Department {
        /** 학부·학과 이름. 프로필 department 에 저장된다. */
        public final String name;
        /** 단과대학 이름. */
        public final String college;
        /** 페이지에 적힌 전공(없으면 빈 목록). 검색과 보조 문구에 쓴다. */
        public final List<String> majors;

        Department(String college, String name, String... majors) {
            this.name = name;
            this.college = college;
            this.majors = Collections.unmodifiableList(Arrays.asList(majors));
        }

        /** 목록의 보조 문구. 예: "소프트웨어융합대학 · 소프트웨어전공" */
        public String subtitle() {
            if (majors.isEmpty()) return college;
            return college + " · " + String.join(", ", majors);
        }
    }

    private static final String HUMANITIES = "글로벌인문ㆍ지역대학";
    private static final String SOCIAL = "사회과학대학";
    private static final String LAW = "법과대학";
    private static final String ECONOMICS = "경상대학";
    private static final String ENGINEERING = "공과대학";
    private static final String DESIGN = "조형대학";
    private static final String SCIENCE = "과학기술대학";
    private static final String ARTS = "예술대학";
    private static final String SPORTS = "체육대학";
    private static final String BUSINESS = "경영대학";
    private static final String SOFTWARE = "소프트웨어융합대학";
    private static final String ARCHITECTURE = "건축대학";
    private static final String AUTOMOTIVE = "자동차모빌리티대학";
    private static final String FUTURE = "미래융합대학";
    private static final String KMU_IBS = "KMU International Business School";

    private static final List<Department> ALL = Collections.unmodifiableList(Arrays.asList(
            new Department(HUMANITIES, "한국어문학부", "국어국문학전공", "글로벌한국어전공"),
            new Department(HUMANITIES, "영어영문학부", "영미어문전공", "글로벌커뮤니케이션영어전공"),
            new Department(HUMANITIES, "중어중문학과"),
            new Department(HUMANITIES, "한국역사학과"),

            new Department(SOCIAL, "행정학과"),
            new Department(SOCIAL, "정치외교학과"),
            new Department(SOCIAL, "사회학과"),
            new Department(SOCIAL, "미디어ㆍ광고학부", "미디어전공", "광고홍보학전공"),
            new Department(SOCIAL, "교육학과"),
            new Department(SOCIAL, "러시아ㆍ유라시아학과"),
            new Department(SOCIAL, "동아시아국제학부", "일본학전공", "중국학전공"),
            new Department(SOCIAL, "글로벌기후환경융합학부"),
            new Department(SOCIAL, "글로벌공생융합학부"),

            new Department(LAW, "법학부", "공법학전공", "사법학전공"),
            new Department(LAW, "기업융합법학과"),

            new Department(ECONOMICS, "경제학과"),
            new Department(ECONOMICS, "국제통상학과"),

            new Department(ENGINEERING, "신소재공학부", "에너지ㆍ모빌리티재료전공", "전자화학재료전공"),
            new Department(ENGINEERING, "기계공학부", "기계공학전공"),
            new Department(ENGINEERING, "건설시스템공학부", "건설시스템공학전공"),
            new Department(ENGINEERING, "전자공학부", "지능형반도체융합전자전공", "지능형ICT융합전공", "모빌리티전력전자융합전공"),
            new Department(ENGINEERING, "양자보안차세대통신학부"),

            new Department(DESIGN, "공업디자인학과"),
            new Department(DESIGN, "시각디자인학과"),
            new Department(DESIGN, "금속공예학과"),
            new Department(DESIGN, "도자공예학과"),
            new Department(DESIGN, "의상디자인학과"),
            new Department(DESIGN, "공간디자인학과"),
            new Department(DESIGN, "영상디자인학과"),
            new Department(DESIGN, "자동차ㆍ운송디자인학과"),
            new Department(DESIGN, "AI디자인학과"),

            new Department(SCIENCE, "산림환경시스템학과"),
            new Department(SCIENCE, "임산생명공학과"),
            new Department(SCIENCE, "나노전자물리학과"),
            new Department(SCIENCE, "응용화학부", "나노소재전공", "바이오의약전공"),
            new Department(SCIENCE, "식품영양학과"),
            new Department(SCIENCE, "정보보안암호수학과"),
            new Department(SCIENCE, "융합바이오공학과"),

            new Department(ARTS, "음악학부", "성악전공", "피아노전공", "관현악전공", "작곡전공"),
            new Department(ARTS, "미술학부", "회화전공", "입체미술전공"),
            new Department(ARTS, "공연예술학부", "연극전공", "영화전공", "무용전공"),

            new Department(SPORTS, "스포츠교육학과"),
            new Department(SPORTS, "스포츠산업레저학과"),
            new Department(SPORTS, "스포츠건강재활학과"),

            new Department(BUSINESS, "경영학부", "경영학전공", "글로벌경영전공"),
            new Department(BUSINESS, "경영정보학부", "비즈니스IT전공"),
            new Department(BUSINESS, "AI빅데이터융합경영학과"),
            new Department(BUSINESS, "기업경영학부", "기업경영전공"),
            new Department(BUSINESS, "회계세무학과"),

            new Department(SOFTWARE, "소프트웨어학부", "소프트웨어전공"),
            new Department(SOFTWARE, "인공지능학부", "인공지능전공"),

            new Department(ARCHITECTURE, "건축학부", "건축설계전공", "건축학전공"),

            new Department(AUTOMOTIVE, "자동차공학과"),
            new Department(AUTOMOTIVE, "자동차IT융합학과"),
            new Department(AUTOMOTIVE, "미래자동차학부", "미래자동차전공"),
            new Department(AUTOMOTIVE, "미래모빌리티학과"),
            new Department(AUTOMOTIVE, "자동차모빌리티대학 전공자율선택"),

            new Department(FUTURE, "인문기술융합학부", "자유전공", "미래융합전공"),

            new Department(KMU_IBS, "International Business")));

    private KookminDepartments() {}

    /** 전체 목록(단과대학 순). */
    public static List<Department> all() {
        return ALL;
    }

    /** 학부·학과 이름, 단과대학, 전공 중 하나에 검색어가 들어간 항목. 대소문자 무시, 비어 있으면 전체. */
    public static List<Department> search(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return ALL;
        List<Department> result = new ArrayList<>();
        for (Department d : ALL) {
            if (contains(d.name, q) || contains(d.college, q) || anyContains(d.majors, q)) result.add(d);
        }
        return result;
    }

    private static boolean contains(String text, String q) {
        return text.toLowerCase(Locale.ROOT).contains(q);
    }

    private static boolean anyContains(List<String> texts, String q) {
        for (String t : texts) if (contains(t, q)) return true;
        return false;
    }
}
