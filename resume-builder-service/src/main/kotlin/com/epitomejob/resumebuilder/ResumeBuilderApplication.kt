package com.epitomejob.resumebuilder

import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication

@SpringBootApplication
class ResumeBuilderApplication

fun main(args: Array<String>) {
  SpringApplication.run(arrayOf(ResumeBuilderApplication::class.java), args)
}
