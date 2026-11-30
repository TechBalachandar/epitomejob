package com.epitomejob

import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.scheduling.annotation.EnableScheduling

@EnableScheduling
@SpringBootApplication
class EpitomeJobApplication

fun main(args: Array<String>) {
  SpringApplication.run(arrayOf(EpitomeJobApplication::class.java), args)
}
