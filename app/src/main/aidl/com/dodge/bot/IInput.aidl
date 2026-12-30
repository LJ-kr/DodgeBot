package com.dodge.bot;

interface IInput {
    void destroy() = 16777114;   // Shizuku가 서비스를 끝낼 때 부르는 번호
    boolean touch(int action, float x, float y, long downTime) = 1;
}
